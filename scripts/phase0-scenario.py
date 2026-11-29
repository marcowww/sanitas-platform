#!/usr/bin/env python3
"""Synthetic end-to-end Phase 0 scenario using only the Python standard library."""

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone


class ApiError(RuntimeError):
    def __init__(self, status, body):
        super().__init__(f"HTTP {status}: {body[:500]}")
        self.status = status
        self.body = body


class TransportError(RuntimeError):
    pass


def request(method, url, payload=None):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    headers = {} if data is None else {"Content-Type": "application/json"}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            body = response.read()
            return None if not body else json.loads(body)
    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        raise ApiError(error.code, body) from error
    except (urllib.error.URLError, TimeoutError) as error:
        raise TransportError(f"request to {url} failed: {error}") from error


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def wait_for(description, check, timeout_seconds=60):
    deadline = time.monotonic() + timeout_seconds
    last_value = None
    while time.monotonic() < deadline:
        last_value = check()
        if last_value:
            return last_value
        time.sleep(0.5)
    raise RuntimeError(f"{description} remained missing or pending after {timeout_seconds}s")


def make_carer(base_url, label, grade, qualifications):
    payload = {
        "firstName": "Synthetic",
        "lastName": label,
        "email": f"phase0-{label.lower()}@example.invalid",
        "phone": "+440000000000",
        "location": "London",
        "grade": grade,
        "qualifications": qualifications,
        "visaStatus": "BRITISH_CITIZEN",
        "maxTravelDistance": 100,
    }
    return request("POST", f"{base_url}/api/carers", payload)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--booking-url", required=True)
    parser.add_argument("--carer-url", required=True)
    parser.add_argument("--read-url", required=True)
    parser.add_argument("--orchestration-url", required=True)
    args = parser.parse_args()

    eligible_carer = make_carer(args.carer_url, "Eligible", "RN", ["BLS"])
    ineligible_carer = make_carer(args.carer_url, "Ineligible", "HCA", [])
    require(eligible_carer.get("id"), "carer service did not return the eligible synthetic carer ID")
    require(ineligible_carer.get("id"), "carer service did not return the ineligible synthetic carer ID")

    start = (datetime.now(timezone.utc).replace(tzinfo=None) + timedelta(days=30)).replace(
        minute=0, second=0, microsecond=0
    )
    end = start + timedelta(hours=8)
    booking = request(
        "POST",
        f"{args.booking_url}/api/bookings",
        {
            "facilityId": str(uuid.uuid4()),
            "shift": "Synthetic day shift",
            "startTime": start.isoformat(timespec="seconds"),
            "endTime": end.isoformat(timespec="seconds"),
            "grade": "RN",
            "hourlyRate": 35.0,
            "location": "London",
            "specialRequirements": "Synthetic Phase 0 demonstration",
            "requiredQualifications": ["BLS"],
        },
    )
    booking_id = booking.get("id")
    require(booking_id, "booking service did not return the synthetic booking ID")

    eligible_id = eligible_carer["id"]
    ineligible_id = ineligible_carer["id"]
    eligible_url = f"{args.read_url}/api/read/shift/{booking_id}/eligible-carers"
    eligible_carers = wait_for(
        "eligibility projection",
        lambda: [
            item
            for item in request("GET", eligible_url)
            if item.get("carerId") == eligible_id
        ],
    )
    require(eligible_carers, "eligible synthetic carer is missing from projection")
    all_projected_carer_ids = {
        item.get("carerId") for item in request("GET", eligible_url)
    }
    require(ineligible_id not in all_projected_carer_ids, "ineligible synthetic carer appeared in projection")
    ineligible_check = wait_for(
        "ineligible result",
        lambda: (
            result
            if (result := request(
                "GET",
                f"{args.read_url}/api/read/carer/{ineligible_id}/shift/{booking_id}/eligible",
            )).get("eligible")
            is False
            else None
        ),
    )
    require(ineligible_check["eligible"] is False, "ineligible path was not rejected by the projection")
    print("OBSERVED: eligibility projection includes the eligible profile and excludes the ineligible profile")
    print("NOTE: projection completeness and freshness are not exposed by the read API")

    invite_payload = {
        "bookingId": booking_id,
        "carerId": eligible_id,
        "invitedBy": "phase0-provider",
    }
    try:
        invitation = request(
            "POST",
            f"{args.orchestration_url}/api/booking-orchestration/invite-carer",
            invite_payload,
        )
    except (ApiError, TransportError) as error:
        try:
            authoritative = request("GET", f"{args.booking_url}/api/bookings/{booking_id}")
        except (ApiError, TransportError) as lookup_error:
            raise RuntimeError(
                "invitation outcome is unconfirmed and authoritative state could not be read"
            ) from lookup_error
        if authoritative.get("status") != "INVITED" or authoritative.get("invitedCarerId") != eligible_id:
            raise RuntimeError(
                "invitation outcome is unconfirmed; inspect the isolated booking state before retrying"
            ) from error
        invitation = {"invitationStatus": "PENDING"}
        print("Observed invitation persisted despite an API error; continuing from authoritative state")
    require(invitation.get("invitationStatus") == "PENDING", "invitation was not confirmed as pending")
    invited_booking = wait_for(
        "authoritative pending invitation",
        lambda: (
            result
            if (result := request("GET", f"{args.booking_url}/api/bookings/{booking_id}")).get("status")
            == "INVITED"
            and result.get("invitedCarerId") == eligible_id
            else None
        ),
    )
    require(invited_booking.get("invitedCarerId") == eligible_id, "invitation target did not match")
    print("PASS: booking write service persisted a pending invitation")

    def invitation_projection_visible():
        shifts = request("GET", f"{args.read_url}/api/read/carer/{eligible_id}/eligible-shifts")
        return next(
            (shift for shift in shifts if shift.get("bookingId") == booking_id and shift.get("status") == "INVITED"),
            None,
        )

    wait_for("invitation status projection", invitation_projection_visible)
    print("PASS: projection observed invitation status (eventual consistency bounded to 60s)")

    accept_payload = {
        "bookingId": booking_id,
        "carerId": eligible_id,
        "bookedBy": "phase0-professional",
        "startTime": start.isoformat(timespec="seconds"),
        "endTime": end.isoformat(timespec="seconds"),
    }
    accept_error = None
    try:
        acceptance = request(
            "POST",
            f"{args.orchestration_url}/api/booking-orchestration/accept-invitation",
            accept_payload,
        )
    except (ApiError, TransportError) as error:
        accept_error = error
        acceptance = {}

    def assignment_confirmed():
        current = request("GET", f"{args.booking_url}/api/bookings/{booking_id}")
        blocks = request("GET", f"{args.carer_url}/api/carers/{eligible_id}/availability/blocks")
        has_block = any(block.get("bookingId") == booking_id for block in blocks)
        if current.get("status") == "BOOKED" and current.get("assignedCarerId") == eligible_id and has_block:
            return current
        return None

    try:
        assigned_booking = wait_for("authoritative assignment and availability block", assignment_confirmed)
    except RuntimeError as error:
        if accept_error is not None:
            raise RuntimeError(
                "acceptance outcome is unconfirmed; booking state and availability must be reconciled"
            ) from accept_error
        raise error
    if accept_error is not None:
        print("Accept response was unconfirmed; booking and availability write APIs confirmed the outcome")
    if accept_error is None:
        require(
            acceptance.get("assignmentStatus") == "CONFIRMED",
            "orchestrator did not confirm the invitation acceptance",
        )
    require(
        assigned_booking.get("assignedCarerId") == eligible_id,
        "authoritative booking state does not show the accepting professional",
    )

    wait_for(
        "booked status projection",
        lambda: next(
            (
                shift
                for shift in request(
                    "GET", f"{args.read_url}/api/read/carer/{eligible_id}/eligible-shifts"
                )
                if shift.get("bookingId") == booking_id and shift.get("status") == "BOOKED"
            ),
            None,
        ),
    )
    print("PASS: acceptance confirmed by booking state, availability block and updated read projection")
    print("Synthetic Phase 0 scenario completed; all created data was held in isolated services")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        print(f"Phase 0 scenario failed: {error}", file=sys.stderr)
        sys.exit(1)
