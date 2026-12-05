#!/usr/bin/env python3
"""
Phase 0 ongoing stack security and dependency hygiene checker.

Checks:
  1. Gradle wrapper properties (parsed uncommented key/value pairs) and gradle-wrapper.jar SHA-256.
  2. docker-compose.yml hygiene via YAML parsing: no floating ':latest' tags, every service image
     pinned with explicit version tag + immutable 64-hex '@sha256:' digest, no network_mode: host,
     and every published port (short or long syntax) bound strictly to 127.0.0.1.
  3. Optional (--osv): Resolves runtimeClasspath and testRuntimeClasspath across all Gradle
     subprojects (including rich version constraints) and queries OSV.dev fail-closed.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import urllib.request

import yaml

EXPECTED_WRAPPER_JAR_SHA256 = "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"
EXPECTED_DIST_SHA256 = "4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b"
EXPECTED_DIST_URL = r"https\://services.gradle.org/distributions/gradle-9.9.3-bin.zip"
MODULES = [
    "shared",
    "booking-service",
    "carer-service",
    "view-maintenance-service",
    "read-api-service",
    "booking-orchestration-service",
]


def parse_properties(text: str) -> dict[str, str]:
    props: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or line.startswith("!"):
            continue
        if "=" in line:
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return props


def check_gradle_wrapper(root: pathlib.Path) -> list[str]:
    errors: list[str] = []
    props_path = root / "gradle/wrapper/gradle-wrapper.properties"
    jar_path = root / "gradle/wrapper/gradle-wrapper.jar"

    if not props_path.is_file():
        return [f"Missing {props_path}"]
    if not jar_path.is_file():
        return [f"Missing {jar_path}"]

    props = parse_properties(props_path.read_text(encoding="utf-8"))
    if props.get("distributionUrl") != EXPECTED_DIST_URL:
        errors.append(
            f"gradle-wrapper.properties unexpected distributionUrl: {props.get('distributionUrl')!r}"
        )
    if props.get("distributionSha256Sum") != EXPECTED_DIST_SHA256:
        errors.append(
            f"gradle-wrapper.properties unexpected distributionSha256Sum: {props.get('distributionSha256Sum')!r}"
        )
    if props.get("validateDistributionUrl") != "true":
        errors.append("gradle-wrapper.properties must set validateDistributionUrl=true")

    actual_jar_sha = hashlib.sha256(jar_path.read_bytes()).hexdigest()
    if actual_jar_sha != EXPECTED_WRAPPER_JAR_SHA256:
        errors.append(
            f"gradle-wrapper.jar SHA-256 mismatch: expected {EXPECTED_WRAPPER_JAR_SHA256}, got {actual_jar_sha}"
        )
    else:
        print(f"[OK] gradle-wrapper.jar SHA-256 verified: {actual_jar_sha}")
    return errors


def check_compose_hygiene(root: pathlib.Path) -> list[str]:
    errors: list[str] = []
    compose_path = root / "docker-compose.yml"
    if not compose_path.is_file():
        return [f"Missing {compose_path}"]

    data = yaml.safe_load(compose_path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or not isinstance(data.get("services"), dict) or not data["services"]:
        return ["docker-compose.yml must define a non-empty 'services' mapping"]

    for svc_name, svc in data["services"].items():
        if not isinstance(svc, dict):
            errors.append(f"Service '{svc_name}' definition is not a mapping")
            continue

        if svc.get("network_mode") == "host":
            errors.append(f"Service '{svc_name}' uses prohibited network_mode: host")

        image = svc.get("image")
        if not isinstance(image, str) or not image.strip():
            errors.append(f"Service '{svc_name}' missing image reference")
        else:
            image = image.strip()
            if ":latest" in image:
                errors.append(f"Service '{svc_name}' uses prohibited floating ':latest' tag: {image}")
            elif not re.match(r"^[a-z0-9./_-]+:[a-zA-Z0-9._-]+@sha256:[a-f0-9]{64}$", image):
                errors.append(f"Service '{svc_name}' image missing explicit tag + 64-hex @sha256 digest: {image}")
            else:
                print(f"[OK] Pinned image ({svc_name}): {image}")

        ports = svc.get("ports") or []
        if not isinstance(ports, list):
            errors.append(f"Service '{svc_name}' ports must be a list")
            continue
        for port_entry in ports:
            if isinstance(port_entry, str):
                if not port_entry.startswith("127.0.0.1:"):
                    errors.append(
                        f"Service '{svc_name}' port is not bound to 127.0.0.1 (Phase 0 localhost-only rule): {port_entry}"
                    )
                else:
                    print(f"[OK] Localhost-only port ({svc_name}): {port_entry}")
            elif isinstance(port_entry, dict):
                if port_entry.get("host_ip") != "127.0.0.1":
                    errors.append(
                        f"Service '{svc_name}' long-syntax port missing host_ip: 127.0.0.1: {port_entry}"
                    )
                else:
                    print(f"[OK] Localhost-only port ({svc_name}): {port_entry}")
            else:
                errors.append(f"Service '{svc_name}' has unsupported port entry: {port_entry!r}")

    return errors


def resolve_gradle_coords(root: pathlib.Path) -> tuple[list[tuple[str, str]], list[str]]:
    coords: set[tuple[str, str]] = set()
    resolution_errors: list[str] = []
    # Supports standard pins, BOM-managed arrows, and Gradle rich constraints like `{strictly 1.15.0} -> 1.15.0`
    arrow_re = re.compile(r"[+\\]---\s+([a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+)(?::[^\n]+?)?\s+->\s+([^\s(]+)")
    plain_re = re.compile(r"[+\\]---\s+([a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+):([^\s({]+)")
    failed_re = re.compile(r"[+\\]---\s+.*\bFAILED\b")

    for mod in MODULES:
        for cfg in ("runtimeClasspath", "testRuntimeClasspath"):
            proc = subprocess.run(
                ["./gradlew", f":{mod}:dependencies", "--configuration", cfg, "--no-daemon", "--console=plain", "-q"],
                cwd=root,
                capture_output=True,
                text=True,
                check=True,
            )
            for line in proc.stdout.splitlines():
                if failed_re.search(line):
                    resolution_errors.append(
                        f"Unresolved Gradle dependency in :{mod} ({cfg}): {line.strip()}"
                    )
                    continue
                m_arrow = arrow_re.search(line)
                if m_arrow:
                    ga, ver = m_arrow.group(1), m_arrow.group(2)
                    if ver != "(*)" and not ver.startswith("{"):
                        coords.add((ga, ver))
                    continue
                m_plain = plain_re.search(line)
                if m_plain:
                    ga, ver = m_plain.group(1), m_plain.group(2)
                    if ver != "(*)" and not ver.startswith("{"):
                        coords.add((ga, ver))
    return sorted(coords), resolution_errors


def check_osv(root: pathlib.Path) -> list[str]:
    coords, resolution_errors = resolve_gradle_coords(root)
    if resolution_errors:
        return resolution_errors
    if not coords:
        return ["Gradle dependency resolution returned 0 Maven coordinates (refusing to fail open)"]

    print(f"[INFO] Scanning {len(coords)} unique resolved Maven coordinates against OSV.dev...")
    findings: list[str] = []
    for i in range(0, len(coords), 100):
        batch = coords[i : i + 100]
        payload = {
            "queries": [{"package": {"name": ga, "ecosystem": "Maven"}, "version": ver} for ga, ver in batch]
        }
        req = urllib.request.Request(
            "https://api.osv.dev/v1/querybatch",
            data=json.dumps(payload).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        results = data.get("results")
        if not isinstance(results, list) or len(results) != len(batch):
            findings.append(
                f"OSV.dev returned malformed batch response (expected {len(batch)} results, got {type(results).__name__})"
            )
            continue
        for (ga, ver), res in zip(batch, results, strict=True):
            vulns = [v["id"] for v in res.get("vulns", [])]
            if vulns:
                findings.append(f"OSV advisory for {ga}:{ver} -> {', '.join(vulns)}")
    if not findings:
        print(f"[OK] Zero OSV advisories across {len(coords)} resolved Maven coordinates.")
    return findings


def main() -> int:
    parser = argparse.ArgumentParser(description="Sanitas Phase 0 stack security & hygiene checker")
    parser.add_argument("--osv", action="store_true", help="Resolve Gradle dependencies and query OSV.dev")
    args = parser.parse_args()

    root = pathlib.Path(__file__).resolve().parent.parent
    errors: list[str] = []
    errors.extend(check_gradle_wrapper(root))
    errors.extend(check_compose_hygiene(root))
    if args.osv:
        errors.extend(check_osv(root))

    if errors:
        print("\nSecurity/hygiene checks FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print("\nAll stack security and hygiene checks PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
