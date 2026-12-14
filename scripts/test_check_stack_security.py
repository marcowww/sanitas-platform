#!/usr/bin/env python3
"""Unit tests verifying that scripts/check-stack-security.py fails closed on unsafe fixtures."""

from __future__ import annotations

import importlib.util
import pathlib
import unittest

SCRIPT_PATH = pathlib.Path(__file__).resolve().parent / "check-stack-security.py"
SPEC = importlib.util.spec_from_file_location("check_stack_security", SCRIPT_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)

VALID_DIGEST = "a" * 64


def valid_service(**overrides: object) -> dict:
    svc: dict[str, object] = {
        "image": f"redis:8.12.0-alpine@sha256:{VALID_DIGEST}",
        "security_opt": ["no-new-privileges:true"],
        "ports": ["127.0.0.1:6379:6379"],
        "volumes": ["redis_8_data:/data"],
    }
    svc.update(overrides)
    return svc


class CheckStackSecurityTest(unittest.TestCase):
    def test_repository_compose_and_wrapper_pass(self) -> None:
        root = SCRIPT_PATH.parent.parent
        self.assertEqual([], MOD.check_gradle_wrapper(root))
        self.assertEqual([], MOD.check_compose_hygiene(root))

    def test_gradle_wrapper_invariants_accept_official_releases_and_reject_unsafe_config(self) -> None:
        valid_994 = {
            "distributionUrl": r"https\://services.gradle.org/distributions/gradle-9.9.4-bin.zip",
            "distributionSha256Sum": "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b",
            "validateDistributionUrl": "true",
        }
        self.assertEqual([], MOD.check_gradle_wrapper_properties(valid_994))

        unsafe = {
            "distributionUrl": r"http\://evil.example/gradle-9.9.4-bin.zip",
            "distributionSha256Sum": "not-a-sha256",
            "validateDistributionUrl": "false",
        }
        errs = MOD.check_gradle_wrapper_properties(unsafe)
        self.assertEqual(3, len(errs))
        self.assertTrue(any("official HTTPS Gradle release" in e for e in errs))
        self.assertTrue(any("distributionSha256Sum" in e for e in errs))
        self.assertTrue(any("validateDistributionUrl=true" in e for e in errs))

    def test_rejects_floating_latest_and_unpinned_image(self) -> None:
        errs = MOD.check_compose_data({"services": {"app": valid_service(image="redis:latest")}})
        self.assertTrue(any("floating ':latest'" in e for e in errs))

        errs2 = MOD.check_compose_data({"services": {"app": valid_service(image="redis:8.12.0-alpine")}})
        self.assertTrue(any("@sha256 digest" in e for e in errs2))

    def test_rejects_non_localhost_ports_short_and_long_syntax(self) -> None:
        errs_short = MOD.check_compose_data({"services": {"app": valid_service(ports=["6379:6379"])}})
        self.assertTrue(any("127.0.0.1" in e for e in errs_short))

        errs_long = MOD.check_compose_data(
            {"services": {"app": valid_service(ports=[{"target": 6379, "published": 6379}])}}
        )
        self.assertTrue(any("host_ip: 127.0.0.1" in e for e in errs_long))

    def test_rejects_privileged_host_namespaces_missing_no_new_privs_and_docker_sock(self) -> None:
        unsafe = valid_service(
            privileged=True,
            network_mode="host",
            pid="host",
            cap_add=["SYS_ADMIN"],
            security_opt=[],
            volumes=["/var/run/docker.sock:/var/run/docker.sock"],
        )
        errs = MOD.check_compose_data({"services": {"unsafe": unsafe}})
        self.assertTrue(any("privileged: true" in e for e in errs))
        self.assertTrue(any("network_mode: host" in e for e in errs))
        self.assertTrue(any("pid: host" in e for e in errs))
        self.assertTrue(any("SYS_ADMIN" in e for e in errs))
        self.assertTrue(any("no-new-privileges:true" in e for e in errs))
        self.assertTrue(any("docker.sock" in e for e in errs))

    def test_rejects_gradle_failed_nodes_and_parses_rich_constraints(self) -> None:
        ok_out = "+--- at.yawk.lz4:lz4-java:{strictly 1.15.0} -> 1.15.0\n"
        coords, errs = MOD.parse_gradle_dependency_output("booking-service", "runtimeClasspath", ok_out)
        self.assertEqual([], errs)
        self.assertIn(("at.yawk.lz4:lz4-java", "1.15.0"), coords)

        bad_out = "+--- com.example:missing-lib:1.0.0 FAILED\n"
        _, bad_errs = MOD.parse_gradle_dependency_output("booking-service", "runtimeClasspath", bad_out)
        self.assertEqual(1, len(bad_errs))
        self.assertIn("FAILED", bad_errs[0])


if __name__ == "__main__":
    unittest.main()
