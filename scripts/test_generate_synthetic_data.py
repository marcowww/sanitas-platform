#!/usr/bin/env python3
"""Unit tests for scripts/generate-synthetic-data.py (#114)."""

from __future__ import annotations

import importlib.util
import json
import re
import sys
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path
from unittest import mock

SCRIPT_PATH = Path(__file__).resolve().parent / "generate-synthetic-data.py"
SPEC = importlib.util.spec_from_file_location("generate_synthetic_data", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
gen = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = gen
SPEC.loader.exec_module(gen)

OFCOM_REGEX = re.compile(r"^\+44 7700 900\d{3}$")


class GenerateSyntheticDataTest(unittest.TestCase):
    def test_seed_determinism_produces_identical_plan(self) -> None:
        anchor = datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
        plan_a = gen.build_plan(seed=123, organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)
        plan_b = gen.build_plan(seed=123, organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)
        plan_c = gen.build_plan(seed=124, organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)

        self.assertEqual(json.dumps(plan_a, sort_keys=True), json.dumps(plan_b, sort_keys=True))
        self.assertNotEqual(json.dumps(plan_a, sort_keys=True), json.dumps(plan_c, sort_keys=True))

    def test_strict_loopback_guard_accepts_loopback_and_rejects_non_local(self) -> None:
        self.assertEqual(gen.ensure_loopback_url("http://127.0.0.1:8001"), "http://127.0.0.1:8001")
        self.assertEqual(gen.ensure_loopback_url("http://localhost:8002/"), "http://localhost:8002")
        self.assertEqual(gen.ensure_loopback_url("http://[::1]:8009"), "http://[::1]:8009")

        rejected = [
            "https://127.0.0.1:8001",
            "http://example.com:8001",
            "http://10.0.0.5:8001",
            "http://192.168.1.10:8001",
            "http://127.0.0.1",
            "http://user:pass@127.0.0.1:8001",
            "http://127.0.0.1:8001/api/bookings",
            "http://127.0.0.1:8001?foo=bar",
            "file:///etc/passwd",
        ]
        for bad_url in rejected:
            with self.subTest(url=bad_url):
                with self.assertRaises(ValueError):
                    gen.ensure_loopback_url(bad_url)

    def test_ofcom_phone_range_and_unique_reserved_emails(self) -> None:
        anchor = datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
        plan = gen.build_plan(seed=7, carers=40, bookings=20, base_time=anchor)

        emails = set()
        phones = set()
        for entry in plan["carers"]:
            payload = entry["payload"]
            email = payload["email"]
            phone = payload["phone"]
            self.assertTrue(email.endswith("@example.test"), f"Unexpected email domain: {email}")
            self.assertRegex(phone, OFCOM_REGEX)
            emails.add(email)
            phones.add(phone)

        self.assertEqual(len(emails), 40)
        self.assertEqual(len(phones), 40)

        with self.assertRaises(ValueError):
            gen.format_ofcom_phone(1000)

    def test_shift_labels_match_start_times_including_overnight(self) -> None:
        anchor = datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
        plan = gen.build_plan(seed=42, carers=12, bookings=24, base_time=anchor)
        expected_hours = {"EARLY": 7, "DAY": 8, "LATE": 14, "NIGHT": 20}

        saw_overnight = False
        for entry in plan["bookings"]:
            payload = entry["payload"]
            start = datetime.fromisoformat(payload["startTime"])
            end = datetime.fromisoformat(payload["endTime"])
            self.assertGreater(end, start, f"endTime must be after startTime for {entry['key']}")
            label = payload["shift"]
            if entry["key"] != "scen_edge_shift_b_backtoback":
                self.assertEqual(start.hour, expected_hours[label], f"Hour mismatch for {entry['key']}")
            if label == "NIGHT":
                self.assertGreater(end.date(), start.date())
                saw_overnight = True

        self.assertTrue(saw_overnight)

    def test_haversine_miles_matches_catchment_fixtures(self) -> None:
        london = gen.UK_SITES[0]
        watford = gen.UK_SITES[1]
        oxford = gen.UK_SITES[2]

        london_watford = gen.haversine_miles(london["latitude"], london["longitude"], watford["latitude"], watford["longitude"])
        london_oxford = gen.haversine_miles(london["latitude"], london["longitude"], oxford["latitude"], oxford["longitude"])

        self.assertGreater(london_watford, 10.0)
        self.assertLess(london_watford, 50.0)
        self.assertGreater(london_oxford, 50.0)

    def test_token_requests_never_include_internal_scopes(self) -> None:
        req = gen.build_token_request(
            sub="synth-admin",
            roles=["ORG_ADMIN"],
            org_id="11111111-1111-1111-1111-111111111111",
            facility_ids=["aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"],
        )
        serialized = json.dumps(req)
        self.assertNotIn("internal:", serialized)
        self.assertNotIn("scope", req)

        with self.assertRaises(ValueError):
            gen.build_token_request(
                sub="bad",
                roles=["INTERNAL:ORCHESTRATE"],
                org_id="11111111-1111-1111-1111-111111111111",
            )

    def test_fail_closed_on_connection_error_or_unexpected_status(self) -> None:
        urls = gen.ServiceUrls(
            booking="http://127.0.0.1:8001",
            carer="http://127.0.0.1:8002",
            view="http://127.0.0.1:8003",
            read_api="http://127.0.0.1:8004",
            orchestrator="http://127.0.0.1:8005",
            auth="http://127.0.0.1:8009",
        )
        plan = gen.build_plan(seed=1, carers=6, bookings=6)
        with mock.patch.object(gen, "http_json", return_value=(0, "Connection error: URLError")):
            with self.assertRaises(RuntimeError):
                gen.execute_plan(plan, urls, verify=False, poll_timeout_seconds=1)

    def test_dry_run_exits_zero_and_writes_token_free_summary(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            out_file = Path(tmpdir) / "summary.json"
            exit_code = gen.main([
                "--seed", "99",
                "--dry-run",
                "--base-time", "2027-05-01T00:00:00Z",
                "--output", str(out_file),
            ])
            self.assertEqual(exit_code, 0)
            written = json.loads(out_file.read_text(encoding="utf-8"))
            self.assertEqual(written["seed"], 99)
            self.assertEqual(written["platformCatchmentRadiusMiles"], 50)
            self.assertNotIn("access_token", json.dumps(written))


if __name__ == "__main__":
    unittest.main()
