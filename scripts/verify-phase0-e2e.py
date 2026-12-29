#!/usr/bin/env python3
"""
Repeatable Phase 0/1 local synthetic end-to-end verification script.

Exercises the 6 localhost-only Sanitas services (including dev-auth-server) using synthetic data only:
  1. Health checks for dev-auth-server (8009), booking-service (8001), carer-service (8002),
     view-maintenance-service (8003), read-api-service (8004, including real Redis /api/read/health),
     and booking-orchestration-service (8005).
  2. Mints synthetic ORG_ADMIN user JWTs from dev-auth-server (never requesting internal:* scopes).
  3. Creates one eligible RN carer and one ineligible HCA carer (carer-service) with London WGS84 coords
     and Ofcom synthetic UK drama phone numbers.
  4. Creates one open RN shift AND one matching HCA control shift (booking-service).
  5. Verifies unknown carer projection returns HTTP 404 (RM-23 / #36), then polls paginated
     read-api-service projections with a bounded timeout to verify BOTH positive controls and
     mutual grade exclusion.
  6. Assigns the eligible RN carer to the RN shift through booking-orchestration-service and checks
     authoritative booking state, carer availability block, and post-booking projection update.
  7. Exercises a conflicting assignment failure path (re-assigning the already-booked shift), requires
     confirmed HTTP 409 Conflict RFC 9457 ProblemDetail, and verifies authoritative state remains intact.

Does NOT touch real personal data, non-local hosts, proxies, redirects, or destructive resets.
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
from datetime import datetime, timedelta, timezone


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, f"Blocked redirect to {newurl}", headers, fp)


LOCAL_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirectHandler())

LONDON_LAT = 51.5074
LONDON_LON = -0.1278


def http_json(
    method: str,
    url: str,
    payload: dict | None = None,
    *,
    bearer_token: str | None = None,
    extra_headers: dict[str, str] | None = None,
    timeout: int = 10,
) -> tuple[int, dict | list | str]:
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Accept": "application/json"}
    if body is not None:
        headers["Content-Type"] = "application/json"
    if bearer_token:
        headers["Authorization"] = f"Bearer {bearer_token}"
    if extra_headers:
        headers.update(extra_headers)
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
    host = parsed.hostname
    if (
        parsed.scheme != "http"
        or host not in {"127.0.0.1", "localhost", "::1"}
        or parsed.username is not None
        or parsed.password is not None
        or parsed.port is None
        or parsed.path not in {"", "/"}
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError(f"Refusing non-localhost or malformed target URL in E2E script: {url}")
    formatted_host = f"[{host}]" if host == "::1" else host
    return f"http://{formatted_host}:{parsed.port}"


def extract_page_items(body: dict | list | str) -> list[dict] | None:
    if isinstance(body, dict) and isinstance(body.get("content"), list):
        return body["content"]
    return None


def fail(message: str) -> int:
    print(f"[FAIL] {message}", file=sys.stderr)
    return 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify local synthetic end-to-end flow")
    parser.add_argument("--booking-url", default="http://127.0.0.1:8001")
    parser.add_argument("--carer-url", default="http://127.0.0.1:8002")
    parser.add_argument("--view-url", default="http://127.0.0.1:8003")
    parser.add_argument("--read-url", default="http://127.0.0.1:8004")
    parser.add_argument("--orchestration-url", default="http://127.0.0.1:8005")
    parser.add_argument("--auth-url", default="http://127.0.0.1:8009")
    parser.add_argument("--poll-timeout-seconds", type=int, default=20)
    args = parser.parse_args()

    try:
        booking_url = ensure_localhost_url(args.booking_url)
        carer_url = ensure_localhost_url(args.carer_url)
        view_url = ensure_localhost_url(args.view_url)
        read_url = ensure_localhost_url(args.read_url)
        orchestration_url = ensure_localhost_url(args.orchestration_url)
        auth_url = ensure_localhost_url(args.auth_url)
    except ValueError as exc:
        return fail(str(exc))

    # 1. Verify all 6 services (and real Redis health check) are UP
    print("1. Checking service health...")
    for name, health_url in [
        ("dev-auth-server", f"{auth_url}/actuator/health"),
        ("booking-service", f"{booking_url}/actuator/health"),
        ("carer-service", f"{carer_url}/actuator/health"),
        ("view-maintenance-service", f"{view_url}/actuator/health"),
        ("read-api-service", f"{read_url}/actuator/health"),
        ("read-api-service (/api/read/health)", f"{read_url}/api/read/health"),
        ("booking-orchestration-service", f"{orchestration_url}/actuator/health"),
    ]:
        code, body = http_json("GET", health_url)
        if code != 200 or not isinstance(body, dict) or body.get("status") != "UP":
            return fail(f"{name} unhealthy ({code}): {body}")
        print(f"  [OK] {name}: UP")

    suffix = uuid.uuid4().hex[:8]
    org_id = str(uuid.uuid4())
    facility_id = str(uuid.uuid4())

    # 2. Mint synthetic ORG_ADMIN user token from dev-auth-server (never requesting internal:* scopes)
    print("2. Minting synthetic ORG_ADMIN token from dev-auth-server...")
    code, token_resp = http_json("POST", f"{auth_url}/dev/tokens", {
        "sub": f"synthetic-e2e-admin-{suffix}",
        "roles": ["ORG_ADMIN"],
        "orgId": org_id,
        "facilityIds": [facility_id],
        "expiresInSeconds": 1800,
    })
    if code != 200 or not isinstance(token_resp, dict) or not token_resp.get("access_token"):
        return fail(f"Failed minting dev token: {code}")
    admin_token = str(token_resp["access_token"])
    print("  [OK] Minted scoped ORG_ADMIN JWT")

    # Confirm unknown projection returns HTTP 404 (RM-23 / #36)
    missing_code, _ = http_json(
        "GET",
        f"{read_url}/api/read/carer/{uuid.uuid4()}/eligible-shifts",
        bearer_token=admin_token,
    )
    if missing_code != 404:
        return fail(f"Expected HTTP 404 for unknown carer projection, got {missing_code}")

    start_dt = (datetime.now(timezone.utc) + timedelta(days=7)).replace(hour=8, minute=0, second=0, microsecond=0)
    end_dt = start_dt + timedelta(hours=8)

    # 3. Create synthetic eligible (RN) and ineligible-for-RN (HCA) carers
    print("3. Creating synthetic carers...")
    code, eligible_carer = http_json(
        "POST",
        f"{carer_url}/api/carers",
        {
            "organisationId": org_id,
            "firstName": "Synthetic",
            "lastName": f"Eligible-{suffix}",
            "email": f"eligible-{suffix}@example.test",
            "phone": "+44 7700 900101",
            "location": "London",
            "latitude": LONDON_LAT,
            "longitude": LONDON_LON,
            "grade": "RN",
            "qualifications": ["BLS", "ACLS"],
            "visaStatus": "CITIZEN",
            "maxTravelDistance": 50,
        },
        bearer_token=admin_token,
    )
    if code != 201 or not isinstance(eligible_carer, dict) or "id" not in eligible_carer:
        return fail(f"Failed creating eligible carer: {code} {eligible_carer}")
    eligible_id = eligible_carer["id"]

    code, ineligible_carer = http_json(
        "POST",
        f"{carer_url}/api/carers",
        {
            "organisationId": org_id,
            "firstName": "Synthetic",
            "lastName": f"Ineligible-{suffix}",
            "email": f"ineligible-{suffix}@example.test",
            "phone": "+44 7700 900102",
            "location": "London",
            "latitude": LONDON_LAT,
            "longitude": LONDON_LON,
            "grade": "HCA",
            "qualifications": ["BLS"],
            "visaStatus": "CITIZEN",
            "maxTravelDistance": 50,
        },
        bearer_token=admin_token,
    )
    if code != 201 or not isinstance(ineligible_carer, dict) or "id" not in ineligible_carer:
        return fail(f"Failed creating ineligible carer: {code} {ineligible_carer}")
    ineligible_id = ineligible_carer["id"]
    print(f"  [OK] Created eligible carer {eligible_id} (RN) and HCA carer {ineligible_id} (HCA)")

    # 4. Create synthetic RN shift and matching HCA control shift
    print("4. Creating synthetic RN shift and HCA control shift...")
    code, booking = http_json(
        "POST",
        f"{booking_url}/api/bookings",
        {
            "organisationId": org_id,
            "facilityId": facility_id,
            "shift": "DAY",
            "startTime": start_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
            "endTime": end_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
            "grade": "RN",
            "hourlyRate": 35.00,
            "location": "London",
            "latitude": LONDON_LAT,
            "longitude": LONDON_LON,
            "specialRequirements": "Synthetic E2E verification shift",
            "requiredQualifications": ["BLS"],
        },
        bearer_token=admin_token,
    )
    if code != 201 or not isinstance(booking, dict) or "id" not in booking:
        return fail(f"Failed creating RN booking: {code} {booking}")
    booking_id = booking["id"]

    code, hca_control_booking = http_json(
        "POST",
        f"{booking_url}/api/bookings",
        {
            "organisationId": org_id,
            "facilityId": facility_id,
            "shift": "DAY",
            "startTime": (start_dt + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "endTime": (end_dt + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "grade": "HCA",
            "hourlyRate": 22.00,
            "location": "London",
            "latitude": LONDON_LAT,
            "longitude": LONDON_LON,
            "specialRequirements": "Synthetic HCA control shift",
            "requiredQualifications": ["BLS"],
        },
        bearer_token=admin_token,
    )
    if code != 201 or not isinstance(hca_control_booking, dict) or "id" not in hca_control_booking:
        return fail(f"Failed creating HCA control booking: {code} {hca_control_booking}")
    hca_control_id = hca_control_booking["id"]
    print(f"  [OK] Created RN booking {booking_id} and HCA control booking {hca_control_id}")

    # 5. Bounded polling for positive projection convergence of BOTH carers
    print(f"5. Polling read-api-service projections (timeout={args.poll_timeout_seconds}s)...")
    deadline = time.monotonic() + args.poll_timeout_seconds
    matched = False
    while time.monotonic() < deadline:
        c1, b1 = http_json("GET", f"{read_url}/api/read/shift/{booking_id}/eligible-carers?size=100", bearer_token=admin_token)
        c2, b2 = http_json("GET", f"{read_url}/api/read/shift/{hca_control_id}/eligible-carers?size=100", bearer_token=admin_token)
        c3, b3 = http_json("GET", f"{read_url}/api/read/carer/{eligible_id}/eligible-shifts?size=100", bearer_token=admin_token)
        c4, b4 = http_json("GET", f"{read_url}/api/read/carer/{ineligible_id}/eligible-shifts?size=100", bearer_token=admin_token)
        rn_carers = extract_page_items(b1)
        hca_carers = extract_page_items(b2)
        rn_carer_shifts = extract_page_items(b3)
        hca_carer_shifts = extract_page_items(b4)
        if (
            c1 == 200 and c2 == 200 and c3 == 200 and c4 == 200
            and rn_carers is not None and hca_carers is not None
            and rn_carer_shifts is not None and hca_carer_shifts is not None
        ):
            rn_carer_ids = {c.get("carerId") for c in rn_carers}
            hca_carer_ids = {c.get("carerId") for c in hca_carers}
            rn_shift_ids = {s.get("bookingId") for s in rn_carer_shifts}
            hca_shift_ids = {s.get("bookingId") for s in hca_carer_shifts}
            if (
                eligible_id in rn_carer_ids
                and booking_id in rn_shift_ids
                and eligible_id not in hca_carer_ids
                and hca_control_id not in rn_shift_ids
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
            "Projections did not converge with positive evidence for both RN and HCA carers within poll timeout."
        )
    print("  [OK] Positive projection convergence verified for both RN and HCA carers, with mutual grade exclusion")

    # 6. Assign eligible RN carer through orchestrator and verify authoritative state + projection update
    print("6. Assigning eligible carer via booking-orchestration-service...")
    assign_payload = {
        "bookingId": booking_id,
        "carerId": eligible_id,
    }
    code, assign_resp = http_json(
        "POST",
        f"{orchestration_url}/api/booking-orchestration/assign-carer",
        assign_payload,
        bearer_token=admin_token,
        extra_headers={"Idempotency-Key": f"e2e-assign-{suffix}"},
    )
    if code != 200 or not isinstance(assign_resp, dict) or assign_resp.get("success") is not True:
        return fail(f"Orchestration assign failed: {code} {assign_resp}")

    code, auth_booking = http_json("GET", f"{booking_url}/api/bookings/{booking_id}", bearer_token=admin_token)
    if code != 200 or not isinstance(auth_booking, dict) or auth_booking.get("status") != "BOOKED" or auth_booking.get("assignedCarerId") != eligible_id:
        return fail(f"Authoritative booking state mismatch: {code} {auth_booking}")

    code, blocks = http_json("GET", f"{carer_url}/api/carers/{eligible_id}/availability/blocks", bearer_token=admin_token)
    if code != 200 or not isinstance(blocks, list) or not any(b.get("bookingId") == booking_id for b in blocks):
        return fail(f"Authoritative carer availability block missing for booking {booking_id}: {code} {blocks}")

    booked_projected = False
    deadline = time.monotonic() + args.poll_timeout_seconds
    while time.monotonic() < deadline:
        code, shifts_page = http_json(
            "GET",
            f"{read_url}/api/read/carer/{eligible_id}/eligible-shifts?size=100",
            bearer_token=admin_token,
        )
        shifts_after = extract_page_items(shifts_page)
        if code == 200 and shifts_after is not None:
            if any(s.get("bookingId") == booking_id and s.get("status") == "BOOKED" for s in shifts_after):
                booked_projected = True
                break
        time.sleep(0.5)
    if not booked_projected:
        return fail("Post-assignment projection update to status=BOOKED did not converge within poll timeout.")
    print("  [OK] Authoritative booking (BOOKED), availability block, and post-booking projection verified")

    # 7. Exercise conflicting / failed path and confirm authoritative state remains intact
    print("7. Exercising conflicting assignment failure path...")
    conflict_payload = {"bookingId": booking_id, "carerId": ineligible_id}
    conflict_code, conflict_resp = http_json(
        "POST",
        f"{orchestration_url}/api/booking-orchestration/assign-carer",
        conflict_payload,
        bearer_token=admin_token,
        extra_headers={"Idempotency-Key": f"e2e-conflict-{suffix}"},
    )
    if (
        conflict_code != 409
        or not isinstance(conflict_resp, dict)
        or conflict_resp.get("status") != 409
        or not conflict_resp.get("detail")
    ):
        return fail(
            f"Expected confirmed HTTP 409 Conflict ProblemDetail for conflicting assignment, got ({conflict_code}): {conflict_resp}"
        )

    code, post_conflict_booking = http_json("GET", f"{booking_url}/api/bookings/{booking_id}", bearer_token=admin_token)
    if code != 200 or not isinstance(post_conflict_booking, dict) or post_conflict_booking.get("assignedCarerId") != eligible_id:
        return fail(f"Authoritative booking altered after failed assignment: {code} {post_conflict_booking}")

    code, ineligible_blocks = http_json("GET", f"{carer_url}/api/carers/{ineligible_id}/availability/blocks", bearer_token=admin_token)
    if code != 200 or not isinstance(ineligible_blocks, list) or len(ineligible_blocks) != 0:
        return fail(f"Unexpected availability block created for failed assignment: {code} {ineligible_blocks}")
    print(f"  [OK] Conflicting assignment rejected honestly (HTTP {conflict_code} ProblemDetail) and authoritative state remained intact")

    print("\nSynthetic end-to-end check PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
