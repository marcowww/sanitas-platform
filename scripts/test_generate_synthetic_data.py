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
    def test_seed_determinism_and_run_id_isolation(self) -> None:
        anchor = datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
        plan_a = gen.build_plan(seed=123, run_id="runA", organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)
        plan_b = gen.build_plan(seed=123, run_id="runA", organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)
        plan_other_seed = gen.build_plan(seed=124, run_id="runA", organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)
        plan_other_run = gen.build_plan(seed=123, run_id="runB", organisations=2, facilities_per_org=2, carers=12, bookings=18, base_time=anchor)

        self.assertEqual(json.dumps(plan_a, sort_keys=True), json.dumps(plan_b, sort_keys=True))
        self.assertNotEqual(json.dumps(plan_a, sort_keys=True), json.dumps(plan_other_seed, sort_keys=True))

        # Two runs with the same seed but different run_ids must differ ONLY in runId, emails, and idempotency keys
        self.assertNotEqual(plan_a["runId"], plan_other_run["runId"])
        emails_a = [c["payload"]["email"] for c in plan_a["carers"]]
        emails_b = [c["payload"]["email"] for c in plan_other_run["carers"]]
        self.assertTrue(set(emails_a).isdisjoint(emails_b))

        keys_a = [a["idempotencyKey"] for a in plan_a["actions"]]
        keys_b = [a["idempotencyKey"] for a in plan_other_run["actions"]]
        self.assertTrue(set(keys_a).isdisjoint(keys_b))

        def strip_run_fields(plan: dict) -> dict:
            cloned = json.loads(json.dumps(plan))
            cloned.pop("runId")
            for c in cloned["carers"]:
                c["payload"].pop("email")
            for a in cloned["actions"]:
                a.pop("idempotencyKey")
            return cloned

        self.assertEqual(
            json.dumps(strip_run_fields(plan_a), sort_keys=True),
            json.dumps(strip_run_fields(plan_other_run), sort_keys=True),
        )

    def test_generator_visa_values_match_work_authorization_java(self) -> None:
        work_auth_path = (
            Path(__file__).resolve().parent.parent
            / "shared/src/main/java/com/healthcare/staffing/shared/events/carer/WorkAuthorization.java"
        )
        source = work_auth_path.read_text(encoding="utf-8")

        accepted_visas: set[str] = set()
        for match in re.finditer(r"case\s+([^->]+)->\s*(UNRESTRICTED|RESTRICTED)\s*;", source):
            accepted_visas.update(re.findall(r'"([A-Z0-9_]+)"', match.group(1)))

        self.assertTrue(accepted_visas, "Failed to parse accepted visa values from WorkAuthorization.java")
        for visa in gen.ELIGIBLE_VISAS:
            self.assertIn(visa, accepted_visas, f"Generator eligible visa '{visa}' is mapped to NONE in WorkAuthorization.java")
        self.assertNotIn(gen.INELIGIBLE_VISA, accepted_visas)

        plan = gen.build_plan(seed=42, run_id="visaCheck", carers=15, bookings=16)
        for entry in plan["carers"]:
            visa = entry["payload"]["visaStatus"]
            if entry["key"] == "ctrl_visa_ineligible":
                self.assertNotIn(visa, accepted_visas)
            else:
                self.assertIn(visa, accepted_visas, f"Carer '{entry['key']}' uses unaccepted visa '{visa}'")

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
            self.assertTrue(payload["startTime"].endswith("Z"), f"startTime must be UTC Instant: {payload['startTime']}")
            self.assertTrue(payload["endTime"].endswith("Z"), f"endTime must be UTC Instant: {payload['endTime']}")
            start = datetime.fromisoformat(payload["startTime"].replace("Z", "+00:00"))
            end = datetime.fromisoformat(payload["endTime"].replace("Z", "+00:00"))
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

    def test_completion_scenario_uses_a_past_shift_and_submits_hours_first(self) -> None:
        anchor = datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
        completion_day = datetime(2026, 3, 1, 0, 0, 0, tzinfo=timezone.utc)
        plan = gen.build_plan(seed=42, carers=12, bookings=24, base_time=anchor, completion_day=completion_day)

        shift = next(b["payload"] for b in plan["bookings"] if b["key"] == "scen_lifecycle_complete")
        self.assertEqual(shift["startTime"], "2026-03-01T08:00:00Z")
        self.assertEqual(shift["endTime"], "2026-03-01T16:00:00Z")

        steps = [a["action"] for a in plan["actions"] if a.get("bookingKey") == "scen_lifecycle_complete"]
        self.assertEqual(steps, ["assign", "submit_worked_hours", "complete"])

        # Dry-run default (completion_day=None) must stay deterministic relative to anchor, not wall-clock time
        dry_plan = gen.build_plan(seed=42, carers=12, bookings=24, base_time=anchor)
        dry_shift = next(b["payload"] for b in dry_plan["bookings"] if b["key"] == "scen_lifecycle_complete")
        self.assertEqual(dry_shift["startTime"], "2027-04-01T08:00:00Z")
        self.assertEqual(dry_shift["endTime"], "2027-04-01T16:00:00Z")

        captured_completion_days: list[object] = []
        original_build_plan = gen.build_plan

        def spy_build_plan(*args, **kwargs):
            captured_completion_days.append(kwargs.get("completion_day"))
            return original_build_plan(*args, **kwargs)

        with unittest.mock.patch.object(gen, "build_plan", side_effect=spy_build_plan):
            exit_code = gen.main(["--seed", "42", "--dry-run", "--scenario", "lifecycle"])
        self.assertEqual(0, exit_code)
        self.assertEqual([None], captured_completion_days)

    def test_default_run_books_suitable_carers_on_30_of_100_shifts(self) -> None:
        for seed in range(1, 31):
            with self.subTest(seed=seed):
                plan = gen.build_plan(seed=seed)
                self.assertEqual(100, len(plan["bookings"]))
                self.assertEqual(30, gen.count_booked(plan["actions"]))

        carers = {c["key"]: c for c in plan["carers"]}
        bookings = {b["key"]: b for b in plan["bookings"]}
        diary: dict[str, list[tuple[str, str]]] = {}
        pool_actions = [a for a in plan["actions"] if "orgIndex" in a]
        self.assertEqual({0, 1}, {a["orgIndex"] for a in pool_actions})
        for act in pool_actions:
            carer, booking = carers[act["carerKey"]], bookings[act["bookingKey"]]
            person, shift = carer["payload"], booking["payload"]
            self.assertFalse(act["carerKey"].startswith("ctrl_") or act["bookingKey"].startswith("ctrl_"))
            self.assertEqual(act["orgIndex"], booking["orgIndex"])
            self.assertEqual(person["organisationId"], shift["organisationId"])
            self.assertEqual(person["grade"], shift["grade"])
            self.assertLessEqual(set(shift["requiredQualifications"]), set(person["qualifications"]))
            self.assertLessEqual(
                gen.haversine_miles(person["latitude"], person["longitude"], shift["latitude"], shift["longitude"]),
                person["maxTravelDistance"] or 50,
            )
            for start, end in diary.setdefault(act["carerKey"], []):
                self.assertTrue(shift["endTime"] <= start or end <= shift["startTime"])
            diary[act["carerKey"]].append((shift["startTime"], shift["endTime"]))

    def test_number_of_booked_shifts_can_be_chosen(self) -> None:
        self.assertEqual(50, gen.count_booked(gen.build_plan(assigned=50)["actions"]))
        self.assertEqual(6, gen.count_booked(gen.build_plan(assigned=0)["actions"]))  # The fixed scenarios
        self.assertEqual(0, gen.count_booked(gen.build_plan(scenarios=["baseline"])["actions"]))
        for bad in (-1, 101):
            with self.assertRaises(ValueError):
                gen.build_plan(assigned=bad)
        with self.assertRaisesRegex(ValueError, "assignments"):
            gen.build_plan(assigned=10, scenarios=["baseline"])

    def test_snapshot_has_suitable_free_carers_and_respects_one_waiting_request_each(self) -> None:
        plan = gen.build_plan(scenarios=["snapshot"], completion_day=datetime(2027, 1, 3, tzinfo=timezone.utc))
        shifts = {b["key"]: b["payload"] for b in plan["bookings"]}
        days = [shifts[f"snap_{stage['key']}"]["startTime"][:10] for stage in gen.SNAPSHOT_STAGES]
        self.assertEqual(len(days), len(set(days)))  # So nobody is needed twice at the same time
        self.assertEqual(["2027-01-03", "2027-01-02", "2027-01-01"], days[:3])
        carers = {c["key"] for c in plan["carers"]}
        waiting: dict[str, str] = {}
        for act in plan["actions"]:
            carer, shift = act.get("carerKey"), act.get("bookingKey")
            self.assertTrue(carer is None or carer in carers)
            if act["action"] in {"take", "take_briefly"}:
                self.assertNotIn(carer, waiting)
                waiting[carer] = shift
            elif act["action"] in {"decline_request", "withdraw_request"}:
                self.assertEqual(shift, waiting.pop(carer))
            elif act["action"] in {"accept_request", "lower_pay"}:
                waiting = {who: where for who, where in waiting.items() if where != shift}
        self.assertEqual(
            {"snap_applicants": 3, "snap_held": 1, "snap_held_expires_soon": 1},
            {shift: list(waiting.values()).count(shift) for shift in waiting.values()},
        )

    def test_snapshot_is_left_out_of_a_small_default_run_but_refused_when_asked_for(self) -> None:
        self.assertIn("snapshot", gen.build_plan()["scenarios"])
        self.assertNotIn("snapshot", gen.build_plan(carers=12, bookings=18)["scenarios"])
        for small in ({"carers": 12}, {"bookings": 20}, {"facilities_per_org": 1}):
            with self.assertRaisesRegex(ValueError, "snapshot needs"):
                gen.build_plan(scenarios=["snapshot"], **small)

    def test_snapshot_changes_only_the_setting_it_needs_and_puts_it_back(self) -> None:
        own = {"way": "HOLD", "holdMinutes": 300, "maxApplicantsPerShift": 7, "applicationMinutes": None}
        saved: list[dict] = []

        def answer(method: str, _url: str, payload: dict | None = None, **_kwargs: object) -> tuple[int, object]:
            if method == "POST":
                raise RuntimeError("stopped halfway")
            if method == "PUT":
                saved.append(payload)
                own.update(payload)
            return 200, {"termsVersion": 1, "version": 4, "own": {k: v for k, v in own.items() if k != "version"}}

        runner = gen.SnapshotRunner(gen.build_plan(), gen.ServiceUrls("", "", "", "", "", ""), "t", {"c": "c"}, {"b": "b"})
        runner.carer_tokens["c"] = "t"
        with mock.patch.object(gen, "http_json", side_effect=answer):
            with self.assertRaisesRegex(RuntimeError, "halfway"):
                runner.step({"action": "take_briefly", "home": 0, "bookingKey": "b", "carerKey": "c"}, "k")
        self.assertEqual({"way": "HOLD", "holdMinutes": 16, "maxApplicantsPerShift": 7, "version": 4}, saved[0])
        self.assertEqual({"way": "HOLD", "holdMinutes": 300, "maxApplicantsPerShift": 7, "version": 4}, saved[1])

    def test_verification_reads_every_page(self) -> None:
        pages = [["a", "b"], ["c"]]

        def answer(_method: str, url: str, **_kwargs: object) -> tuple[int, object]:
            number = int(url.rsplit("page=", 1)[1])
            return 200, {"content": [{"bookingId": i} for i in pages[number]], "last": number == len(pages) - 1}

        with mock.patch.object(gen, "http_json", side_effect=answer):
            self.assertEqual({"a", "b", "c"}, gen.read_eligible_shift_ids("http://127.0.0.1:8004", "x", "t"))
        with mock.patch.object(gen, "http_json", return_value=(404, {})):
            self.assertIsNone(gen.read_eligible_shift_ids("http://127.0.0.1:8004", "x", "t"))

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
