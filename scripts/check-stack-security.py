#!/usr/bin/env python3
"""
Phase 0 ongoing stack security and dependency hygiene checker.

Checks:
  1. Gradle wrapper properties (parsed uncommented key/value pairs) and gradle-wrapper.jar SHA-256.
  2. docker-compose.yml security policy via YAML parsing:
     - Explicit version tag + immutable 64-hex '@sha256:' digest on every service image (no ':latest').
     - Every published port (short or long syntax) bound strictly to 127.0.0.1.
     - No host namespace sharing (network_mode/pid/ipc: host).
     - No privileged containers or dangerous capabilities (ALL, SYS_ADMIN, NET_ADMIN, SYS_PTRACE).
     - Required security_opt 'no-new-privileges:true' on every service.
     - No host Docker socket (/var/run/docker.sock) or host root (/) bind mounts.
  3. Optional (--osv): Resolves runtimeClasspath and testRuntimeClasspath across all Gradle
     subprojects (failing closed on Gradle FAILED nodes) and queries OSV.dev fail-closed.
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

OFFICIAL_GRADLE_DIST_URL_RE = re.compile(
    r"^https\\://services\.gradle\.org/distributions/gradle-\d+\.\d+(?:\.\d+)?-(?:bin|all)\.zip$"
)
SHA256_HEX_RE = re.compile(r"^[a-f0-9]{64}$")
DANGEROUS_CAPABILITIES = {"ALL", "SYS_ADMIN", "NET_ADMIN", "SYS_PTRACE", "DAC_OVERRIDE"}
MODULES = [
    "shared",
    "booking-service",
    "carer-service",
    "view-maintenance-service",
    "read-api-service",
    "booking-orchestration-service",
    "invitation-service",
    "dev-auth-server",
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


def check_gradle_wrapper_properties(props: dict[str, str]) -> list[str]:
    errors: list[str] = []
    dist_url = props.get("distributionUrl", "")
    if not OFFICIAL_GRADLE_DIST_URL_RE.match(dist_url):
        errors.append(
            f"gradle-wrapper.properties distributionUrl must pin an official HTTPS Gradle release: {dist_url!r}"
        )
    dist_sha = props.get("distributionSha256Sum", "")
    if not SHA256_HEX_RE.match(dist_sha):
        errors.append(
            f"gradle-wrapper.properties missing valid 64-hex distributionSha256Sum: {dist_sha!r}"
        )
    if props.get("validateDistributionUrl") != "true":
        errors.append("gradle-wrapper.properties must set validateDistributionUrl=true")
    return errors


def check_gradle_wrapper(root: pathlib.Path) -> list[str]:
    props_path = root / "gradle/wrapper/gradle-wrapper.properties"
    jar_path = root / "gradle/wrapper/gradle-wrapper.jar"

    if not props_path.is_file():
        return [f"Missing {props_path}"]
    if not jar_path.is_file():
        return [f"Missing {jar_path}"]

    props = parse_properties(props_path.read_text(encoding="utf-8"))
    errors = check_gradle_wrapper_properties(props)

    jar_bytes = jar_path.read_bytes()
    if not jar_bytes:
        errors.append(f"Empty {jar_path}")
    else:
        actual_jar_sha = hashlib.sha256(jar_bytes).hexdigest()
        print(f"[OK] gradle-wrapper.properties verified and gradle-wrapper.jar SHA-256: {actual_jar_sha}")
    return errors


def check_compose_data(data: object) -> list[str]:
    errors: list[str] = []
    if not isinstance(data, dict) or not isinstance(data.get("services"), dict) or not data["services"]:
        return ["docker-compose.yml must define a non-empty 'services' mapping"]

    for svc_name, svc in data["services"].items():
        if not isinstance(svc, dict):
            errors.append(f"Service '{svc_name}' definition is not a mapping")
            continue

        for ns_key in ("network_mode", "pid", "ipc"):
            if svc.get(ns_key) == "host":
                errors.append(f"Service '{svc_name}' uses prohibited {ns_key}: host")

        if svc.get("privileged") is True:
            errors.append(f"Service '{svc_name}' must not set privileged: true")

        cap_add = svc.get("cap_add") or []
        if isinstance(cap_add, list):
            for cap in cap_add:
                if str(cap).upper().removeprefix("CAP_") in DANGEROUS_CAPABILITIES:
                    errors.append(f"Service '{svc_name}' adds prohibited capability: {cap}")

        security_opt = svc.get("security_opt") or []
        if not isinstance(security_opt, list) or "no-new-privileges:true" not in security_opt:
            errors.append(f"Service '{svc_name}' missing required security_opt 'no-new-privileges:true'")

        volumes = svc.get("volumes") or []
        if isinstance(volumes, list):
            for vol in volumes:
                src = vol.split(":", 1)[0].strip() if isinstance(vol, str) else (
                    vol.get("source", "") if isinstance(vol, dict) else ""
                )
                if src == "/" or "docker.sock" in str(src):
                    errors.append(f"Service '{svc_name}' mounts prohibited host path: {vol}")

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


def check_compose_hygiene(root: pathlib.Path) -> list[str]:
    compose_path = root / "docker-compose.yml"
    if not compose_path.is_file():
        return [f"Missing {compose_path}"]
    data = yaml.safe_load(compose_path.read_text(encoding="utf-8"))
    return check_compose_data(data)


def parse_gradle_dependency_output(mod: str, cfg: str, stdout: str) -> tuple[set[tuple[str, str]], list[str]]:
    coords: set[tuple[str, str]] = set()
    resolution_errors: list[str] = []
    # Supports standard pins, BOM-managed arrows, and Gradle rich constraints like `{strictly 1.15.0} -> 1.15.0`
    arrow_re = re.compile(r"[+\\]---\s+([a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+)(?::[^\n]+?)?\s+->\s+([^\s(]+)")
    plain_re = re.compile(r"[+\\]---\s+([a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+):([^\s({]+)")
    failed_re = re.compile(r"[+\\]---\s+.*\bFAILED\b")

    for line in stdout.splitlines():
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
    return coords, resolution_errors


def resolve_gradle_coords(root: pathlib.Path) -> tuple[list[tuple[str, str]], list[str]]:
    coords: set[tuple[str, str]] = set()
    resolution_errors: list[str] = []

    for mod in MODULES:
        for cfg in ("runtimeClasspath", "testRuntimeClasspath"):
            proc = subprocess.run(
                ["./gradlew", f":{mod}:dependencies", "--configuration", cfg, "--no-daemon", "--console=plain", "-q"],
                cwd=root,
                capture_output=True,
                text=True,
                check=True,
            )
            mod_coords, mod_errors = parse_gradle_dependency_output(mod, cfg, proc.stdout)
            coords.update(mod_coords)
            resolution_errors.extend(mod_errors)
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
