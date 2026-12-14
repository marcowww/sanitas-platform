#!/usr/bin/env python3
"""
Repeatable Phase 0 synthetic end-to-end verification script.

Exercises the 5 localhost-only Sanitas services using synthetic data only:
  1. Health checks for booking-service (8001), carer-service (8002),
     view-maintenance-service (8003), read-api-service (8004), and
     booking-orchestration-service (8005).
  2. Creates one eligible RN carer and one ineligible HCA carer (carer-service).
  3. Creates one open RN shift AND one matching HCA control shift (booking-service).
  4. Polls read-api-service with a bounded timeout to verify BOTH:
     - Positive projection proof for the eligible RN carer on the RN shift (and
       exclusion from the HCA control shift).
     - Positive projection proof for the HCA carer on the HCA control shift
       (proving the HCA carer's event was projected, not merely absent) AND
       exclusion from the RN shift on both read endpoints.
  5. Assigns the eligible RN carer to the RN shift through
     booking-orchestration-service and checks authoritative booking state,
     carer availability block, and post-booking projection update.
  6. Exercises a conflicting assignment failure path (re-assigning the already-
     booked shift), requires confirmed HTTP 409 Conflict RFC 9457 ProblemDetail,
     and verifies authoritative state remains intact.

Does NOT touch real personal data, non-local hosts, proxies, redirects, or
destructive resets.
"""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, f"Blocked redirect to {newurl}", headers, fp)


LOCAL_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirectHandler())


def http_json(method: str, url: str, payload: dict | None = None, timeout: int = 10) -> tuple[int, dict | list | str]:
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Accept": "application/json"}
    if body is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with LOCAL_OPENER.open(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else "")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw else ""
        except json.JSONDecodeError:
            parsed = raw
        return e.code, parsed
    except (urllib.error.URLError, TimeoutError) as e:
        return 0, f"Connection error: {e}"


def ensure_localhost_url(url: str) -> str:
    parsed = urllib.parse.urlsplit(url)
    if (
        parsed.scheme != "http"
        or parsed.hostname not in {"127.0.0.1", "localhost"}
        or parsed.username is not None
        or parsed.password is not None
        or parsed.port is None
        or parsed.path not in {"", "/"}
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError(f"Refusing non-localhost or malformed target URL in Phase 0 script: {url}")
    return f"http://{parsed.hostname}:{parsed.port}"


def fail(message: str) -> int:
    print(f"[FAIL] {message}", file=sys.stderr)
    return 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Phase 0 local synthetic end-to-end flow")
    parser.add_argument("--booking-url", default="http://127.0.0.1:8001")
    parser.add_argument("--carer-url", default="http://127.0.0.1:8002")
    parser.add_argument("--view-url", default="http://127.0.0.1:8003")
    parser.add_argument("--read-url", default="http://127.0.0.1:8004")
    parser.add_argument("--orchestration-url", default="http://127.0.0.1:8005")
    parser.add_argument("--poll-timeout-seconds", type=int, default=20)
    args = parser.parse_args()

    try:
        booking_url = ensure_localhost_url(args.booking_url)
        carer_url = ensure_localhost_url(args.carer_url)
        view_url = ensure_localhost_url(args.view_url)
        read_url = ensure_localhost_url(args.read_url)
        orchestration_url = ensure_localhost_url(args.orchestration_url)
    except ValueError as exc:
        return fail(str(exc))

    # 1. Verify all 5 services are healthy
    print("1. Checking service health...")
    for name, base in [
        ("booking-service", booking_url),
        ("carer-service", carer_url),
        ("view-maintenance-service", view_url),
        ("read-api-service", read_url),
        ("booking-orchestration-service", orchestration_url),
    ]:
        code, body = http_json("GET", f"{base}/actuator/health")
        if code != 200 or not isinstance(body, dict) or body.get("status") != "UP":
            return fail(f"{name} unhealthy ({code}): {body}")
        print(f"  [OK] {name}: UP")

    suffix = uuid.uuid4().hex[:8]
    start_dt = (datetime.now() + timedelta(days=7)).replace(hour=8, minute=0, second=0, microsecond=0)
    end_dt = start_dt + timedelta(hours=8)

    # 2. Create synthetic eligible (RN) and ineligible-for-RN (HCA) carers
    print("2. Creating synthetic carers...")
    code, eligible_carer = http_json("POST", f"{carer_url}/api/carers", {
        "firstName": "Synthetic",
        "lastName": f"Eligible-{suffix}",
        "email": f"eligible-{suffix}@example.test",
        "phone": "+440000000101",
        "location": "London",
        "grade": "RN",
        "qualifications": ["BLS", "ACLS"],
        "visaStatus": "CITIZEN",
        "maxTravelDistance": 50,
    })
    if code != 201 or not isinstance(eligible_carer, dict) or "id" not in eligible_carer:
        return fail(f"Failed creating eligible carer: {code} {eligible_carer}")
    eligible_id = eligible_carer["id"]

    code, ineligible_carer = http_json("POST", f"{carer_url}/api/carers", {
        "firstName": "Synthetic",
        "lastName": f"Ineligible-{suffix}",
        "email": f"ineligible-{suffix}@example.test",
        "phone": "+440000000102",
        "location": "London",
        "grade": "HCA",
        "qualifications": ["BLS"],
        "visaStatus": "CITIZEN",
        "maxTravelDistance": 50,
    })
    if code != 201 or not isinstance(ineligible_carer, dict) or "id" not in ineligible_carer:
        return fail(f"Failed creating ineligible carer: {code} {ineligible_carer}")
    ineligible_id = ineligible_carer["id"]
    print(f"  [OK] Created eligible carer {eligible_id} (RN) and HCA carer {ineligible_id} (HCA)")

    # 3. Create synthetic RN shift and matching HCA control shift
    print("3. Creating synthetic RN shift and HCA control shift...")
    facility_id = "11111111-1111-1111-1111-111111111111"
    code, booking = http_json("POST", f"{booking_url}/api/bookings", {
        "facilityId": facility_id,
        "shift": "DAY",
        "startTime": start_dt.strftime("%Y-%m-%dT%H:%M:%S"),
        "endTime": end_dt.strftime("%Y-%m-%dT%H:%M:%S"),
        "grade": "RN",
        "hourlyRate": 35.00,
        "location": "London",
        "specialRequirements": "Synthetic E2E verification shift",
        "requiredQualifications": ["BLS"],
    })
    if code != 201 or not isinstance(booking, dict) or "id" not in booking:
        return fail(f"Failed creating RN booking: {code} {booking}")
    booking_id = booking["id"]

    code, hca_control_booking = http_json("POST", f"{booking_url}/api/bookings", {
        "facilityId": facility_id,
        "shift": "DAY",
        "startTime": (start_dt + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S"),
        "endTime": (end_dt + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S"),
        "grade": "HCA",
        "hourlyRate": 22.00,
        "location": "London",
        "specialRequirements": "Synthetic HCA control shift",
        "requiredQualifications": ["BLS"],
    })
    if code != 201 or not isinstance(hca_control_booking, dict) or "id" not in hca_control_booking:
        return fail(f"Failed creating HCA control booking: {code} {hca_control_booking}")
    hca_control_id = hca_control_booking["id"]
    print(f"  [OK] Created RN booking {booking_id} and HCA control booking {hca_control_id}")

    # 4. Bounded polling for positive projection convergence of BOTH carers
    print(f"4. Polling read-api-service projections (timeout={args.poll_timeout_seconds}s)...")
    deadline = time.monotonic() + args.poll_timeout_seconds
    matched = False
    while time.monotonic() < deadline:
        c1, rn_carers = http_json("GET", f"{read_url}/api/read/shift/{booking_id}/eligible-carers")
        c2, hca_carers = http_json("GET", f"{read_url}/api/read/shift/{hca_control_id}/eligible-carers")
        c3, rn_carer_shifts = http_json("GET", f"{read_url}/api/read/carer/{eligible_id}/eligible-shifts")
        c4, hca_carer_shifts = http_json("GET", f"{read_url}/api/read/carer/{ineligible_id}/eligible-shifts")
        if (
            c1 == 200 and c2 == 200 and c3 == 200 and c4 == 200
            and isinstance(rn_carers, list) and isinstance(hca_carers, list)
            and isinstance(rn_carer_shifts, list) and isinstance(hca_carer_shifts, list)
        ):
            rn_carer_ids = {c.get("carerId") for c in rn_carers}
            hca_carer_ids = {c.get("carerId") for c in hca_carers}
            rn_shift_ids = {s.get("bookingId") for s in rn_carer_shifts}
            hca_shift_ids = {s.get("bookingId") for s in hca_carer_shifts}
            if (
                # Positive RN match + exclusion from HCA control shift
                eligible_id in rn_carer_ids
                and booking_id in rn_shift_ids
                and eligible_id not in hca_carer_ids
                and hca_control_id not in rn_shift_ids
                # Positive HCA projection proof via HCA control shift + confirmed exclusion from RN shift
                and ineligible_id in hca_carer_ids
                and hca_control_id in hca_shift_ids
                and ineligible_id not in rn_carer_ids
                and booking_id not in hca_shift_ids
            ):
                matched = True
                break
        time.sleep(0.5)

    if not matched:
        return fail(
            "Projections did not converge with positive evidence for both RN and HCA carers within poll timeout "
            "(exclusion cannot be confirmed when a projection is missing or pending)."
        )
    print("  [OK] Positive projection convergence verified for both RN and HCA carers, with mutual grade exclusion")

    # 5. Assign eligible RN carer through orchestrator and verify authoritative state + projection update
    print("5. Assigning eligible carer via booking-orchestration-service...")
    assign_payload = {
        "bookingId": booking_id,
        "carerId": eligible_id,
        "bookedBy": "synthetic-phase0-verifier",
        "startTime": start_dt.strftime("%Y-%m-%dT%H:%M:%S"),
        "endTime": end_dt.strftime("%Y-%m-%dT%H:%M:%S"),
    }
    code, assign_resp = http_json("POST", f"{orchestration_url}/api/booking-orchestration/assign-carer", assign_payload)
    if code != 200 or not isinstance(assign_resp, dict) or assign_resp.get("success") is not True:
        return fail(f"Orchestration assign failed: {code} {assign_resp}")

    code, auth_booking = http_json("GET", f"{booking_url}/api/bookings/{booking_id}")
    if code != 200 or not isinstance(auth_booking, dict) or auth_booking.get("status") != "BOOKED" or auth_booking.get("assignedCarerId") != eligible_id:
        return fail(f"Authoritative booking state mismatch: {code} {auth_booking}")

    code, blocks = http_json("GET", f"{carer_url}/api/carers/{eligible_id}/availability/blocks")
    if code != 200 or not isinstance(blocks, list) or not any(b.get("bookingId") == booking_id for b in blocks):
        return fail(f"Authoritative carer availability block missing for booking {booking_id}: {code} {blocks}")

    booked_projected = False
    deadline = time.monotonic() + args.poll_timeout_seconds
    while time.monotonic() < deadline:
        code, shifts_after = http_json("GET", f"{read_url}/api/read/carer/{eligible_id}/eligible-shifts")
        if code == 200 and isinstance(shifts_after, list):
            if any(s.get("bookingId") == booking_id and s.get("status") == "BOOKED" for s in shifts_after):
                booked_projected = True
                break
        time.sleep(0.5)
    if not booked_projected:
        return fail("Post-assignment projection update to status=BOOKED did not converge within poll timeout.")
    print("  [OK] Authoritative booking (BOOKED), availability block, and post-booking projection verified")

    # 6. Exercise conflicting / failed path and confirm authoritative state remains intact
    print("6. Exercising conflicting assignment failure path...")
    conflict_payload = dict(assign_payload, carerId=ineligible_id)
    conflict_code, conflict_resp = http_json("POST", f"{orchestration_url}/api/booking-orchestration/assign-carer", conflict_payload)
    if (
        conflict_code != 409
        or not isinstance(conflict_resp, dict)
        or conflict_resp.get("status") != 409
        or not conflict_resp.get("detail")
    ):
        return fail(
            f"Expected confirmed HTTP 409 Conflict ProblemDetail for conflicting assignment, got ({conflict_code}): {conflict_resp}"
        )

    code, post_conflict_booking = http_json("GET", f"{booking_url}/api/bookings/{booking_id}")
    if code != 200 or not isinstance(post_conflict_booking, dict) or post_conflict_booking.get("assignedCarerId") != eligible_id:
        return fail(f"Authoritative booking altered after failed assignment: {code} {post_conflict_booking}")

    code, ineligible_blocks = http_json("GET", f"{carer_url}/api/carers/{ineligible_id}/availability/blocks")
    if code != 200 or not isinstance(ineligible_blocks, list) or len(ineligible_blocks) != 0:
        return fail(f"Unexpected availability block created for failed assignment: {code} {ineligible_blocks}")
    print(f"  [OK] Conflicting assignment rejected honestly (HTTP {conflict_code} ProblemDetail) and authoritative state remained intact")

    print("\nPhase 0 synthetic end-to-end check PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
