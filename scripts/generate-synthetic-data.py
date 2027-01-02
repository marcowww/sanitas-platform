#!/usr/bin/env python3
"""
Deterministic, stdlib-only, loopback-only, auth-aware synthetic data generator for Sanitas (#114).

Generates reproducible UK-first synthetic organisations, facilities, carers, shifts,
orchestrated assignments, lifecycle transitions, and edge cases against the local stack
with OIDC resource-server authentication via dev-auth-server (http://127.0.0.1:8009).

Safety guarantees:
  - Strictly loopback-only targets (127.0.0.1, localhost, ::1); never accepts non-local URLs.
  - Never uses proxies or follows HTTP redirects.
  - Never resets, deletes, or flushes datastores.
  - Never requests or embeds internal:* scopes; assignments and pullouts go through
    booking-orchestration-service.
  - Uses Ofcom synthetic UK drama phone numbers (+44 7700 900000..900999) and reserved
    @example.test emails only.
  - Fails closed on HTTP status 0, connection errors, timeouts, unexpected statuses, or
    verification mismatches (exits non-zero without printing bearer tokens).
"""

from __future__ import annotations

import argparse
import json
import math
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

EARTH_RADIUS_MILES = 3958.7613
DEFAULT_PLATFORM_CATCHMENT_MILES = 50
OFCOM_DRAMA_MIN = 900000
OFCOM_DRAMA_MAX = 900999

ALLOWED_USER_ROLES = frozenset({"ORG_ADMIN", "FACILITY_MANAGER", "CARER", "VERIFIER"})
VALID_SCENARIOS = ("baseline", "assignments", "lifecycle", "edge-cases", "snapshot")

# Fixed UK synthetic sites with real WGS84 coordinates (miles geometry):
#   London Central <-> Watford   ~= 15.3 miles (inside 50-mile catchment, outside 10-mile carer cap)
#   London Central <-> Oxford    ~= 51.3 miles (outside 50-mile hard platform catchment)
#   Manchester     <-> Salford   ~=  2.0 miles (inside catchment)
#   Manchester     <-> Liverpool ~= 31.3 miles (inside catchment)
UK_SITES: tuple[dict[str, Any], ...] = (
    {"name": "London Central", "latitude": 51.5074, "longitude": -0.1278},
    {"name": "Watford", "latitude": 51.6565, "longitude": -0.3903},
    {"name": "Oxford", "latitude": 51.7520, "longitude": -1.2577},
    {"name": "Manchester", "latitude": 53.4808, "longitude": -2.2426},
    {"name": "Salford", "latitude": 53.4875, "longitude": -2.2901},
    {"name": "Liverpool", "latitude": 53.4084, "longitude": -2.9916},
)

FIRST_NAMES: tuple[str, ...] = (
    "Alex", "Sam", "Jordan", "Taylor", "Morgan", "Casey", "Riley", "Jamie",
    "Avery", "Quinn", "Rowan", "Finley", "Harper", "Ellis", "Reese", "Skyler",
)
LAST_NAMES: tuple[str, ...] = (
    "Synth", "Demo", "Sample", "Fixture", "Mock", "Placeholder", "Template", "Baseline",
)

GRADES: tuple[str, ...] = ("RN", "HCA", "SENIOR_CARER", "RMN")
QUALIFICATIONS_BY_GRADE: dict[str, tuple[str, ...]] = {
    "RN": ("BLS", "ACLS", "MEDICATION_ADMIN"),
    "HCA": ("BLS", "SAFEGUARDING"),
    "SENIOR_CARER": ("BLS", "MEDICATION_ADMIN", "DEMENTIA_CARE"),
    "RMN": ("BLS", "SAFEGUARDING", "DEMENTIA_CARE"),
}
ELIGIBLE_VISAS: tuple[str, ...] = ("CITIZEN", "SETTLED", "PERMANENT_RESIDENT", "BRITISH_CITIZEN", "WORK_VISA")
INELIGIBLE_VISA = "VISA_REQUIRED"

POOL_CARER_NOTE = "Synthetic pool carer"
POOL_BOOKING_NOTE = "Synthetic pool booking"
DEFAULT_ASSIGNED_SHARE = 0.3
REST_BETWEEN_SHIFTS = timedelta(hours=11)

# The snapshot scenario: one shift in each stage that the other scenarios don't leave behind.
# `status` is what booking-service must say afterwards; `past` is how many days before the completion day.
SNAPSHOT_CARERS = 8
SNAPSHOT_MIN_CARERS, SNAPSHOT_MIN_BOOKINGS = 20, 40
# The services accept nothing shorter than 15 minutes
EXPIRES_SOON_MINUTES = 16
SNAPSHOT_STAGES: tuple[dict[str, Any], ...] = (
    {"key": "past_unfilled", "title": "Over, nobody was booked", "home": 0, "status": "OPEN", "past": 0},
    {"key": "past_no_hours", "title": "Over, no hours sent yet", "home": 0, "status": "BOOKED", "past": 1, "steps": [
        ("assign", 1)]},
    {"key": "hours_to_approve", "title": "Hours sent, waiting for approval", "home": 0, "status": "BOOKED", "past": 2, "steps": [
        ("assign", 2), ("submit_worked_hours", 2)]},
    {"key": "invited", "title": "Invitation waiting", "home": 0, "status": "OPEN", "steps": [("invite", 1)]},
    {"key": "invitation_declined", "title": "Invitation declined", "home": 0, "status": "OPEN", "steps": [
        ("invite", 2), ("decline_invitation", 2)]},
    {"key": "invitation_withdrawn", "title": "Invitation withdrawn", "home": 0, "status": "OPEN", "steps": [
        ("invite", 3), ("withdraw_invitation", 3)]},
    {"key": "invitation_expires_soon", "title": f"Invitation that expires in {EXPIRES_SOON_MINUTES} minutes", "home": 0,
     "status": "OPEN", "steps": [("invite_briefly", 4)]},
    {"key": "request_declined", "title": "Request declined", "home": 0, "status": "OPEN", "requests": True, "steps": [
        ("take", 5), ("decline_request", 5)]},
    {"key": "request_withdrawn", "title": "Request withdrawn", "home": 0, "status": "OPEN", "requests": True, "steps": [
        ("take", 6), ("withdraw_request", 6)]},
    {"key": "request_closed_by_change", "title": "Request closed, because the pay was lowered", "home": 0, "status": "OPEN",
     "requests": True, "steps": [("take", 7), ("lower_pay", None)]},
    {"key": "applicant_chosen", "title": "Two applied, one was chosen", "home": 1, "status": "BOOKED", "requests": True, "steps": [
        ("take", 5), ("take", 6), ("accept_request", 5)]},
    {"key": "applicants", "title": "Three carers applied", "home": 1, "status": "OPEN", "requests": True, "steps": [
        ("take", 6), ("take", 7), ("take", 8)]},
    {"key": "held", "title": "Held for a carer", "home": 0, "status": "HELD", "requests": True, "steps": [("take", 1)]},
    {"key": "held_expires_soon", "title": f"Held, expires in {EXPIRES_SOON_MINUTES} minutes", "home": 0, "status": "HELD",
     "requests": True, "steps": [("take_briefly", 2)]},
)

# Shift labels strictly aligned with UTC start hour and duration (including overnight NIGHT)
SHIFT_WINDOWS: tuple[dict[str, Any], ...] = (
    {"label": "EARLY", "start_hour": 7, "duration_hours": 8},
    {"label": "DAY", "start_hour": 8, "duration_hours": 8},
    {"label": "LATE", "start_hour": 14, "duration_hours": 8},
    {"label": "NIGHT", "start_hour": 20, "duration_hours": 12},
)

HOURLY_RATES_BY_GRADE: dict[str, float] = {
    "RN": 36.50,
    "HCA": 18.75,
    "SENIOR_CARER": 23.50,
    "RMN": 38.00,
}


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, f"Blocked redirect to {newurl}", headers, fp)


LOCAL_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirectHandler())


def haversine_miles(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    d_lat = math.radians(lat2 - lat1)
    d_lon = math.radians(lon2 - lon1)
    r_lat1 = math.radians(lat1)
    r_lat2 = math.radians(lat2)
    a = math.sin(d_lat / 2.0) ** 2 + math.cos(r_lat1) * math.cos(r_lat2) * math.sin(d_lon / 2.0) ** 2
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(max(0.0, 1.0 - a)))
    return round(EARTH_RADIUS_MILES * c, 2)


def ensure_loopback_url(url: str) -> str:
    """Strictly validates that a target URL is plain HTTP pointing at a loopback host with explicit port."""
    parsed = urllib.parse.urlsplit(url)
    host = parsed.hostname
    if (
        parsed.scheme != "http"
        or host not in {"127.0.0.1", "localhost", "::1"}
        or parsed.username is not None
        or parsed.password is not None
        or parsed.port is None
        or parsed.port < 1
        or parsed.port > 65535
        or parsed.path not in {"", "/"}
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError(f"Refusing non-loopback or malformed target URL: {url}")
    formatted_host = f"[{host}]" if host == "::1" else host
    return f"http://{formatted_host}:{parsed.port}"


def format_ofcom_phone(index: int) -> str:
    """Returns a guaranteed-synthetic UK Ofcom drama phone number (+44 7700 900000..900999)."""
    number = OFCOM_DRAMA_MIN + index
    if index < 0 or number > OFCOM_DRAMA_MAX:
        raise ValueError(f"Phone index {index} exceeds Ofcom UK drama range (max {OFCOM_DRAMA_MAX - OFCOM_DRAMA_MIN + 1} entries)")
    return f"+44 7700 {number:06d}"


def build_token_request(
    *,
    sub: str,
    roles: list[str],
    org_id: str,
    facility_ids: list[str] | None = None,
    carer_id: str | None = None,
    expires_in_seconds: int = 3600,
) -> dict[str, Any]:
    """Builds a dev-auth-server /dev/tokens request. Never includes scope or internal:* claims."""
    if not roles:
        raise ValueError("roles must not be empty")
    normalized_roles = [r.strip().upper() for r in roles]
    for role in normalized_roles:
        if role not in ALLOWED_USER_ROLES or role.startswith("INTERNAL"):
            raise ValueError(f"Forbidden or unsupported role requested: {role}")
    payload: dict[str, Any] = {
        "sub": sub,
        "roles": normalized_roles,
        "orgId": org_id,
        "expiresInSeconds": expires_in_seconds,
    }
    if facility_ids:
        payload["facilityIds"] = list(facility_ids)
    if carer_id:
        payload["carerId"] = carer_id
    return payload


def deterministic_uuid(rng: random.Random) -> str:
    return str(uuid.UUID(int=rng.getrandbits(128), version=4))


def format_utc_instant(dt: datetime) -> str:
    """Formats a UTC datetime as ISO-8601 UTC Instant string (trailing Z) accepted by Phase 2+ APIs (#29)."""
    utc_dt = dt.astimezone(timezone.utc)
    return utc_dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def resolve_scenarios(requested: list[str] | None) -> list[str]:
    if not requested or "all" in requested:
        return list(VALID_SCENARIOS)
    ordered = ["baseline"]
    for name in VALID_SCENARIOS:
        if name in requested and name not in ordered:
            ordered.append(name)
    return ordered


def parse_base_time(raw: str | None) -> datetime:
    if raw is None:
        tomorrow = datetime.now(timezone.utc).date() + timedelta(days=2)
        return datetime(tomorrow.year, tomorrow.month, tomorrow.day, 0, 0, 0, tzinfo=timezone.utc)
    normalized = raw.strip().replace("Z", "+00:00")
    parsed = datetime.fromisoformat(normalized)
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc).replace(hour=0, minute=0, second=0, microsecond=0)


def normalize_run_id(run_id: str | None, *, dry_run: bool = False) -> str:
    """Returns a validated run identifier used to keep emails and idempotency keys unique across repeated runs."""
    if run_id is None or not run_id.strip():
        return "dryrun" if dry_run else uuid.uuid4().hex[:8]
    cleaned = run_id.strip()
    if len(cleaned) > 24 or not all(ch.isalnum() or ch in "-_" for ch in cleaned):
        raise ValueError("run_id must be 1-24 ASCII alphanumeric, hyphen, or underscore characters")
    return cleaned


def count_booked(actions: list[dict[str, Any]]) -> int:
    """Counts the shifts that still have a carer booked after every action."""
    booked: set[str] = set()
    for act in actions:
        if act["action"] in {"assign", "accept_request"} and act["expectedStatus"] == 200:
            booked.add(act["bookingKey"])
        elif act["action"] in {"pullout", "cancel", "complete"}:
            booked.discard(act["bookingKey"])
    return len(booked)


def plan_pool_assignments(
    rng: random.Random, carers: list[dict[str, Any]], bookings: list[dict[str, Any]], wanted: int
) -> list[dict[str, Any]]:
    """Books up to `wanted` pool shifts, each for a pool carer who fits it, sharing the work evenly.

    Control carers and shifts are left alone, because --verify relies on them.
    """
    pool = [c for c in carers if c["roleNote"] == POOL_CARER_NOTE]
    shifts = [b for b in bookings if b["roleNote"] == POOL_BOOKING_NOTE]
    rng.shuffle(shifts)
    diary: dict[str, list[tuple[datetime, datetime]]] = {c["key"]: [] for c in pool}

    actions: list[dict[str, Any]] = []
    for booking in shifts:
        if len(actions) >= wanted:
            break
        shift = booking["payload"]
        start = datetime.fromisoformat(shift["startTime"].replace("Z", "+00:00"))
        end = datetime.fromisoformat(shift["endTime"].replace("Z", "+00:00"))

        def fits(carer: dict[str, Any]) -> bool:
            person = carer["payload"]
            distance = haversine_miles(
                person["latitude"], person["longitude"], shift["latitude"], shift["longitude"]
            )
            return (
                carer["orgIndex"] == booking["orgIndex"]
                and person["grade"] == shift["grade"]
                and set(shift["requiredQualifications"]) <= set(person["qualifications"])
                and distance <= (person["maxTravelDistance"] or DEFAULT_PLATFORM_CATCHMENT_MILES)
                and all(
                    end + REST_BETWEEN_SHIFTS <= other_start or other_end + REST_BETWEEN_SHIFTS <= start
                    for other_start, other_end in diary[carer["key"]]
                )
            )

        chosen = min(filter(fits, pool), key=lambda c: len(diary[c["key"]]), default=None)
        if chosen is None:
            continue
        diary[chosen["key"]].append((start, end))
        actions.append({
            "scenario": "assignments",
            "action": "assign",
            "orgIndex": booking["orgIndex"],
            "bookingKey": booking["key"],
            "carerKey": chosen["key"],
            "expectedStatus": 200,
        })
    return actions


def build_plan(
    *,
    seed: int = 42,
    run_id: str = "dryrun",
    organisations: int = 2,
    facilities_per_org: int = 2,
    carers: int = 40,
    bookings: int = 100,
    assigned: int | None = None,
    scenarios: list[str] | None = None,
    base_time: datetime | None = None,
    completion_day: datetime | None = None,
) -> dict[str, Any]:
    """Builds a completely deterministic logical dataset and scenario execution plan."""
    run_id = normalize_run_id(run_id, dry_run=True)
    if organisations < 1 or organisations > 10:
        raise ValueError("organisations must be between 1 and 10")
    if facilities_per_org < 1 or facilities_per_org > 10:
        raise ValueError("facilities_per_org must be between 1 and 10")
    if carers < 5 or carers > 200:
        raise ValueError("carers must be between 5 and 200 (minimum 5 for control cohort)")
    if bookings < 5 or bookings > 400:
        raise ValueError("bookings must be between 5 and 400 (minimum 5 for control cohort)")

    active_scenarios = resolve_scenarios(scenarios)
    has_room = carers >= SNAPSHOT_MIN_CARERS and bookings >= SNAPSHOT_MIN_BOOKINGS and facilities_per_org >= 2
    if "snapshot" in active_scenarios and not has_room:
        if scenarios and "snapshot" in scenarios:
            raise ValueError(
                f"snapshot needs at least {SNAPSHOT_MIN_CARERS} carers, {SNAPSHOT_MIN_BOOKINGS} bookings "
                "and 2 facilities per organisation"
            )
        active_scenarios = [name for name in active_scenarios if name != "snapshot"]
    if assigned is not None and "assignments" not in active_scenarios:
        raise ValueError("assigned needs the assignments scenario")
    if assigned is None:
        assigned = int(bookings * DEFAULT_ASSIGNED_SHARE)
    if assigned < 0 or assigned > bookings:
        raise ValueError("assigned must be between 0 and the number of bookings")
    anchor = base_time if base_time is not None else datetime(2027, 5, 1, 0, 0, 0, tzinfo=timezone.utc)
    # Worked hours can only be recorded once a shift has started and ended, so the completion
    # scenario needs a past day. Live runs pass one; the default keeps dry plans deterministic.
    completed_shift_day = completion_day if completion_day is not None else anchor - timedelta(days=30)
    rng = random.Random(seed)

    org_plans: list[dict[str, Any]] = []
    for org_idx in range(organisations):
        org_id = deterministic_uuid(rng)
        facs: list[dict[str, Any]] = []
        for fac_idx in range(facilities_per_org):
            site = UK_SITES[(org_idx * 3 + fac_idx) % len(UK_SITES)]
            facs.append({
                "key": f"org{org_idx}-fac{fac_idx}",
                "facilityId": deterministic_uuid(rng),
                "site": site["name"],
                "latitude": site["latitude"],
                "longitude": site["longitude"],
            })
        org_plans.append({
            "orgIndex": org_idx,
            "organisationId": org_id,
            "facilities": facs,
        })

    # Ensure Org 0 has London Central (fac 0), Watford (fac 1 if >=2), and an Oxford site reference
    london = UK_SITES[0]
    watford = UK_SITES[1]
    oxford = UK_SITES[2]
    org0 = org_plans[0]
    org0_fac0 = org0["facilities"][0]["facilityId"]
    org0_fac1 = org0["facilities"][1]["facilityId"] if len(org0["facilities"]) > 1 else org0_fac0

    carer_plans: list[dict[str, Any]] = []
    phone_counter = 0

    def add_carer(
        *,
        key: str,
        org_idx: int,
        first_name: str,
        last_name: str,
        site: dict[str, Any],
        grade: str,
        qualifications: list[str],
        visa_status: str,
        max_travel_distance: int | None,
        role_note: str,
    ) -> None:
        nonlocal phone_counter
        idx = len(carer_plans)
        carer_plans.append({
            "key": key,
            "orgIndex": org_idx,
            "organisationId": org_plans[org_idx]["organisationId"],
            "roleNote": role_note,
            "payload": {
                "organisationId": org_plans[org_idx]["organisationId"],
                "firstName": first_name,
                "lastName": last_name,
                "email": f"synth-s{seed}-r{run_id}-o{org_idx}-c{idx:04d}@example.test",
                "phone": format_ofcom_phone(phone_counter),
                "location": site["name"],
                "latitude": site["latitude"],
                "longitude": site["longitude"],
                "grade": grade,
                "qualifications": qualifications,
                "visaStatus": visa_status,
                "maxTravelDistance": max_travel_distance,
            },
        })
        phone_counter += 1

    # 5 deterministic control carers in Org 0 exercising every D-17 axis
    add_carer(
        key="ctrl_rn_primary",
        org_idx=0,
        first_name="Alex",
        last_name="ControlRN",
        site=london,
        grade="RN",
        qualifications=["BLS", "ACLS", "MEDICATION_ADMIN"],
        visa_status="CITIZEN",
        max_travel_distance=50,
        role_note="Primary eligible RN in London (50mi platform catchment)",
    )
    add_carer(
        key="ctrl_rn_narrow_radius",
        org_idx=0,
        first_name="Sam",
        last_name="NarrowRadius",
        site=london,
        grade="RN",
        qualifications=["BLS", "ACLS"],
        visa_status="CITIZEN",
        max_travel_distance=10,
        role_note="London RN narrowed to 10mi (matches London control, soft-excluded from Watford ~15.3mi)",
    )
    add_carer(
        key="ctrl_hca",
        org_idx=0,
        first_name="Jordan",
        last_name="ControlHCA",
        site=london,
        grade="HCA",
        qualifications=["BLS", "SAFEGUARDING"],
        visa_status="SETTLED",
        max_travel_distance=50,
        role_note="HCA positive control (matches HCA shift, excluded from RN shifts)",
    )
    add_carer(
        key="ctrl_visa_ineligible",
        org_idx=0,
        first_name="Taylor",
        last_name="NoWorkAuth",
        site=london,
        grade="RN",
        qualifications=["BLS", "ACLS"],
        visa_status=INELIGIBLE_VISA,
        max_travel_distance=50,
        role_note="Ineligible RN (WorkAuthorization.NONE -> 0 matches)",
    )
    add_carer(
        key="ctrl_oxford_rn",
        org_idx=0,
        first_name="Morgan",
        last_name="OxfordRN",
        site=oxford,
        grade="RN",
        qualifications=["BLS", "ACLS"],
        visa_status="WORK_VISA",
        max_travel_distance=50,
        role_note="Oxford RN (~51.3mi from London -> hard-excluded outside 50mi catchment, matches Oxford control)",
    )

    # Dedicated carers for assignment, lifecycle, and edge-case scenarios (within --carers budget or appended)
    extra_specials = [
        ("scen_assign_rn", london, "RN", ["BLS", "ACLS"], "CITIZEN", 40, "Assignment scenario RN"),
        ("scen_lifecycle_rn", london, "RN", ["BLS", "ACLS"], "WORK_VISA", 30, "Lifecycle pullout/cancel/complete RN"),
        ("scen_edge_backtoback_rn", london, "RN", ["BLS", "ACLS"], "CITIZEN", 50, "Edge-case back-to-back & overlap RN"),
        ("scen_edge_suspended_rn", london, "RN", ["BLS", "ACLS"], "CITIZEN", 50, "Edge-case suspended carer"),
    ]
    for key, site, grade, quals, visa, max_dist, note in extra_specials:
        if len(carer_plans) < carers:
            add_carer(
                key=key,
                org_idx=0,
                first_name=FIRST_NAMES[len(carer_plans) % len(FIRST_NAMES)],
                last_name=f"{LAST_NAMES[len(carer_plans) % len(LAST_NAMES)]}{len(carer_plans)}",
                site=site,
                grade=grade,
                qualifications=quals,
                visa_status=visa,
                max_travel_distance=max_dist,
                role_note=note,
            )

    if "snapshot" in active_scenarios:
        for number in range(1, SNAPSHOT_CARERS + 1):
            add_carer(
                key=f"snap_rn_{number}",
                org_idx=0,
                first_name=FIRST_NAMES[number + 7],
                last_name=f"Snapshot{number}",
                site=london,
                grade="RN",
                qualifications=["BLS", "ACLS"],
                visa_status="CITIZEN",
                max_travel_distance=50,
                role_note="Snapshot carer",
            )

    while len(carer_plans) < carers:
        idx = len(carer_plans)
        org_idx = idx % organisations
        site = UK_SITES[(org_idx * 3 + rng.randint(0, 2)) % len(UK_SITES)]
        grade = GRADES[rng.randrange(len(GRADES))]
        base_quals = list(QUALIFICATIONS_BY_GRADE[grade])
        quals = base_quals[: rng.randint(1, len(base_quals))]
        visa = ELIGIBLE_VISAS[rng.randrange(len(ELIGIBLE_VISAS))]
        max_dist = rng.choice([None, 15, 25, 35, 50])
        add_carer(
            key=f"carer_{idx:03d}",
            org_idx=org_idx,
            first_name=FIRST_NAMES[rng.randrange(len(FIRST_NAMES))],
            last_name=f"{LAST_NAMES[rng.randrange(len(LAST_NAMES))]}{idx}",
            site=site,
            grade=grade,
            qualifications=quals,
            visa_status=visa,
            max_travel_distance=max_dist,
            role_note=POOL_CARER_NOTE,
        )

    booking_plans: list[dict[str, Any]] = []

    def add_booking(
        *,
        key: str,
        org_idx: int,
        facility_id: str,
        site: dict[str, Any],
        day_offset: int,
        shift_window: dict[str, Any],
        grade: str,
        required_qualifications: list[str],
        special_requirements: str,
        role_note: str,
        custom_start_hour: int | None = None,
        custom_duration_hours: int | None = None,
        custom_day: datetime | None = None,
    ) -> None:
        start_hour = custom_start_hour if custom_start_hour is not None else shift_window["start_hour"]
        duration = custom_duration_hours if custom_duration_hours is not None else shift_window["duration_hours"]
        day = custom_day if custom_day is not None else anchor + timedelta(days=day_offset)
        start_dt = day + timedelta(hours=start_hour)
        end_dt = start_dt + timedelta(hours=duration)
        booking_plans.append({
            "key": key,
            "orgIndex": org_idx,
            "organisationId": org_plans[org_idx]["organisationId"],
            "roleNote": role_note,
            "payload": {
                "organisationId": org_plans[org_idx]["organisationId"],
                "facilityId": facility_id,
                "shift": shift_window["label"],
                "startTime": format_utc_instant(start_dt),
                "endTime": format_utc_instant(end_dt),
                "grade": grade,
                "hourlyRate": HOURLY_RATES_BY_GRADE[grade],
                "location": site["name"],
                "latitude": site["latitude"],
                "longitude": site["longitude"],
                "specialRequirements": special_requirements,
                "requiredQualifications": required_qualifications,
            },
        })

    # 4 deterministic OPEN control shifts in Org 0 (never mutated by scenarios)
    add_booking(
        key="ctrl_london_rn_open",
        org_idx=0,
        facility_id=org0_fac0,
        site=london,
        day_offset=1,
        shift_window=SHIFT_WINDOWS[1],  # DAY 08:00-16:00
        grade="RN",
        required_qualifications=["BLS"],
        special_requirements="Control London RN open shift",
        role_note="London RN positive control (matched by primary + narrow-radius RNs, not HCA/Oxford/no-visa)",
    )
    add_booking(
        key="ctrl_watford_rn_open",
        org_idx=0,
        facility_id=org0_fac1,
        site=watford,
        day_offset=2,
        shift_window=SHIFT_WINDOWS[0],  # EARLY 07:00-15:00
        grade="RN",
        required_qualifications=["BLS"],
        special_requirements="Control Watford RN open shift (~15.3mi from London)",
        role_note="Watford RN control (matched by 50mi London RN, soft-excluded for 10mi narrow-radius RN)",
    )
    add_booking(
        key="ctrl_london_hca_open",
        org_idx=0,
        facility_id=org0_fac0,
        site=london,
        day_offset=3,
        shift_window=SHIFT_WINDOWS[2],  # LATE 14:00-22:00
        grade="HCA",
        required_qualifications=["BLS"],
        special_requirements="Control London HCA open shift",
        role_note="London HCA positive control (proves HCA carer projected while excluded from RN shifts)",
    )
    add_booking(
        key="ctrl_oxford_rn_open",
        org_idx=0,
        facility_id=org0_fac0,
        site=oxford,
        day_offset=4,
        shift_window=SHIFT_WINDOWS[3],  # NIGHT 20:00-08:00 overnight
        grade="RN",
        required_qualifications=["BLS"],
        special_requirements="Control Oxford RN overnight shift (~51.3mi from London)",
        role_note="Oxford RN positive control (proves Oxford carer projected, hard-excluded from London shifts)",
    )

    # Scenario bookings (added cleanly when scenarios are requested)
    scenario_specs: list[tuple[str, dict[str, Any]]] = []
    if "assignments" in active_scenarios:
        scenario_specs.append(("scen_assign_shift", {
            "day_offset": 6, "window": SHIFT_WINDOWS[1], "site": london,
            "grade": "RN", "quals": ["BLS"], "desc": "Assigned RN shift via orchestrator",
        }))
    if "lifecycle" in active_scenarios:
        scenario_specs.extend([
            ("scen_lifecycle_pullout", {
                "day_offset": 7, "window": SHIFT_WINDOWS[1], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Lifecycle pullout shift",
            }),
            ("scen_lifecycle_cancel_open", {
                "day_offset": 8, "window": SHIFT_WINDOWS[0], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Lifecycle cancel OPEN shift",
            }),
            ("scen_lifecycle_cancel_booked", {
                "day_offset": 9, "window": SHIFT_WINDOWS[2], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Lifecycle cancel BOOKED shift",
            }),
            ("scen_lifecycle_complete", {
                "day_offset": 10, "window": SHIFT_WINDOWS[1], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Lifecycle complete BOOKED shift",
                "day": completed_shift_day,
            }),
        ])
    if "edge-cases" in active_scenarios:
        scenario_specs.extend([
            ("scen_edge_shift_a", {
                "day_offset": 12, "window": SHIFT_WINDOWS[1], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Back-to-back shift A [08:00, 16:00)",
                "start_hour": 8, "duration": 8,
            }),
            ("scen_edge_shift_b_backtoback", {
                "day_offset": 12, "window": SHIFT_WINDOWS[2], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Back-to-back shift B [16:00, 22:00)",
                "start_hour": 16, "duration": 6,
            }),
            ("scen_edge_shift_c_overlap", {
                "day_offset": 12, "window": SHIFT_WINDOWS[2], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Overlapping shift C [14:00, 22:00) expected 409",
                "start_hour": 14, "duration": 8,
            }),
            ("scen_edge_shift_suspended", {
                "day_offset": 13, "window": SHIFT_WINDOWS[1], "site": london,
                "grade": "RN", "quals": ["BLS"], "desc": "Shift targeting SUSPENDED carer expected 409",
            }),
        ])

    for key, spec in scenario_specs:
        add_booking(
            key=key,
            org_idx=0,
            facility_id=org0_fac0,
            site=spec["site"],
            day_offset=spec["day_offset"],
            shift_window=spec["window"],
            grade=spec["grade"],
            required_qualifications=spec["quals"],
            special_requirements=spec["desc"],
            role_note=spec["desc"],
            custom_start_hour=spec.get("start_hour"),
            custom_duration_hours=spec.get("duration"),
            custom_day=spec.get("day"),
        )

    if "snapshot" in active_scenarios:
        for number, stage in enumerate(SNAPSHOT_STAGES):
            add_booking(
                key=f"snap_{stage['key']}",
                org_idx=0,
                facility_id=(org0_fac0, org0_fac1)[stage["home"]],
                site=(london, watford)[stage["home"]],
                day_offset=29 + number,
                shift_window=SHIFT_WINDOWS[1],
                grade="RN",
                required_qualifications=["BLS"],
                special_requirements=f"Snapshot: {stage['title']}",
                role_note=f"Snapshot: {stage['title']}",
                custom_day=completed_shift_day - timedelta(days=stage["past"]) if "past" in stage else None,
            )

    while len(booking_plans) < bookings:
        idx = len(booking_plans)
        org_idx = idx % organisations
        org_facs = org_plans[org_idx]["facilities"]
        fac = org_facs[rng.randrange(len(org_facs))]
        site = {"name": fac["site"], "latitude": fac["latitude"], "longitude": fac["longitude"]}
        window = SHIFT_WINDOWS[rng.randrange(len(SHIFT_WINDOWS))]
        grade = GRADES[rng.randrange(len(GRADES))]
        req_quals = [QUALIFICATIONS_BY_GRADE[grade][0]]
        add_booking(
            key=f"booking_{idx:03d}",
            org_idx=org_idx,
            facility_id=fac["facilityId"],
            site=site,
            day_offset=15 + (idx % 14),
            shift_window=window,
            grade=grade,
            required_qualifications=req_quals,
            special_requirements=f"Synthetic {window['label']} shift ({grade})",
            role_note=POOL_BOOKING_NOTE,
        )

    scenario_actions: list[dict[str, Any]] = []
    carer_keys = {c["key"] for c in carer_plans}
    assign_carer = "scen_assign_rn" if "scen_assign_rn" in carer_keys else "ctrl_rn_primary"
    lifecycle_carer = "scen_lifecycle_rn" if "scen_lifecycle_rn" in carer_keys else "ctrl_rn_primary"
    edge_b2b_carer = "scen_edge_backtoback_rn" if "scen_edge_backtoback_rn" in carer_keys else "ctrl_rn_primary"
    edge_susp_carer = "scen_edge_suspended_rn" if "scen_edge_suspended_rn" in carer_keys else None

    if "assignments" in active_scenarios:
        scenario_actions.append({
            "scenario": "assignments",
            "action": "assign",
            "bookingKey": "scen_assign_shift",
            "carerKey": assign_carer,
            "expectedStatus": 200,
        })
    if "lifecycle" in active_scenarios:
        scenario_actions.extend([
            {"scenario": "lifecycle", "action": "assign", "bookingKey": "scen_lifecycle_pullout", "carerKey": lifecycle_carer, "expectedStatus": 200},
            {"scenario": "lifecycle", "action": "pullout", "bookingKey": "scen_lifecycle_pullout", "carerKey": lifecycle_carer, "expectedStatus": 200},
            {"scenario": "lifecycle", "action": "cancel", "bookingKey": "scen_lifecycle_cancel_open", "expectedStatus": 204},
            {"scenario": "lifecycle", "action": "assign", "bookingKey": "scen_lifecycle_cancel_booked", "carerKey": lifecycle_carer, "expectedStatus": 200},
            {"scenario": "lifecycle", "action": "cancel", "bookingKey": "scen_lifecycle_cancel_booked", "expectedStatus": 204},
            {"scenario": "lifecycle", "action": "assign", "bookingKey": "scen_lifecycle_complete", "carerKey": lifecycle_carer, "expectedStatus": 200},
            {"scenario": "lifecycle", "action": "submit_worked_hours", "bookingKey": "scen_lifecycle_complete", "expectedStatus": 200},
            {"scenario": "lifecycle", "action": "complete", "bookingKey": "scen_lifecycle_complete", "expectedStatus": 200},
        ])
    if "edge-cases" in active_scenarios:
        scenario_actions.extend([
            {"scenario": "edge-cases", "action": "assign", "bookingKey": "scen_edge_shift_a", "carerKey": edge_b2b_carer, "expectedStatus": 200},
            {"scenario": "edge-cases", "action": "assign", "bookingKey": "scen_edge_shift_b_backtoback", "carerKey": edge_b2b_carer, "expectedStatus": 200},
            {"scenario": "edge-cases", "action": "assign", "bookingKey": "scen_edge_shift_c_overlap", "carerKey": edge_b2b_carer, "expectedStatus": 409},
        ])
        if edge_susp_carer is not None:
            scenario_actions.extend([
                {"scenario": "edge-cases", "action": "suspend_carer", "carerKey": edge_susp_carer, "expectedStatus": 200},
                {"scenario": "edge-cases", "action": "assign", "bookingKey": "scen_edge_shift_suspended", "carerKey": edge_susp_carer, "expectedStatus": 409},
            ])

    if "snapshot" in active_scenarios:
        for home, way in ((0, "HOLD"), (1, "APPLY")):
            scenario_actions.append({"scenario": "snapshot", "action": "choose_way", "home": home, "way": way, "expectedStatus": 200})
        for stage in SNAPSHOT_STAGES:
            for action, number in stage.get("steps", ()):
                scenario_actions.append({
                    "scenario": "snapshot",
                    "action": action,
                    "home": stage["home"],
                    "bookingKey": f"snap_{stage['key']}",
                    "expectedStatus": 201 if action in {"invite", "invite_briefly"} else 200,
                    **({"carerKey": f"snap_rn_{number}"} if number else {}),
                    **({"needsRequests": True} if stage.get("requests") else {}),
                })

    if "assignments" in active_scenarios:
        missing = assigned - count_booked(scenario_actions)
        scenario_actions.extend(plan_pool_assignments(rng, carer_plans, booking_plans, missing))

    for idx, act in enumerate(scenario_actions):
        act["idempotencyKey"] = f"synth-s{seed}-r{run_id}-act-{idx:03d}"

    return {
        "seed": seed,
        "runId": run_id,
        "baseTimeUtc": anchor.isoformat(),
        "platformCatchmentRadiusMiles": DEFAULT_PLATFORM_CATCHMENT_MILES,
        "scenarios": active_scenarios,
        "organisations": org_plans,
        "carers": carer_plans,
        "bookings": booking_plans,
        "actions": scenario_actions,
        "assignedWanted": assigned if "assignments" in active_scenarios else None,
    }


@dataclass(frozen=True)
class ServiceUrls:
    booking: str
    carer: str
    view: str
    read_api: str
    orchestrator: str
    auth: str
    invitation: str = "http://127.0.0.1:8006"


def http_json(
    method: str,
    url: str,
    payload: dict[str, Any] | None = None,
    *,
    bearer_token: str | None = None,
    extra_headers: dict[str, str] | None = None,
    timeout: int = 10,
) -> tuple[int, Any]:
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
        return 0, f"Connection error: {type(e).__name__}"


def redact_response_summary(body: Any) -> str:
    """Produces a compact, token/PII-safe error summary."""
    if isinstance(body, dict):
        safe_keys = [k for k in ("status", "title", "detail", "type", "correlationId") if k in body]
        if safe_keys:
            return json.dumps({k: body[k] for k in safe_keys})
        return f"object keys={sorted(body.keys())}"
    if isinstance(body, list):
        return f"list(len={len(body)})"
    text = str(body)
    return text[:200]


def mint_dev_token(auth_url: str, token_request: dict[str, Any]) -> str:
    code, body = http_json("POST", f"{auth_url}/dev/tokens", token_request)
    if code != 200 or not isinstance(body, dict) or not body.get("access_token"):
        raise RuntimeError(f"Failed minting dev token (HTTP {code}): {redact_response_summary(body)}")
    return str(body["access_token"])


class SnapshotRunner:
    """Runs the steps of the snapshot scenario, each as the person who would do it in the web app."""

    def __init__(self, plan: dict[str, Any], urls: ServiceUrls, token: str, carers: dict[str, str], bookings: dict[str, str]):
        self.plan, self.urls, self.token = plan, urls, token
        self.carers, self.bookings = carers, bookings
        self.shifts = {entry["key"]: entry["payload"] for entry in plan["bookings"]}
        self.org = plan["organisations"][0]
        self.carer_tokens: dict[str, str] = {}
        self.started: dict[tuple[str, str], str] = {}  # the request or invitation of a carer for a shift
        self.requests_off = False

    def carer_token(self, key: str) -> str:
        if key not in self.carer_tokens:
            self.carer_tokens[key] = mint_dev_token(self.urls.auth, build_token_request(
                sub=f"synth-carer-{self.carers[key]}", roles=["CARER"],
                org_id=self.org["organisationId"], carer_id=self.carers[key],
            ))
        return self.carer_tokens[key]

    def settings(self, home: int, **changes: Any) -> tuple[int, Any]:
        """Changes only what is named: saving replaces every value, and an earlier run may have left some."""
        url = f"{self.urls.booking}/api/shift-settings?facilityId={self.org['facilities'][home]['facilityId']}"
        code, now = http_json("GET", url, bearer_token=self.token)
        if code != 200:
            return code, now
        kept = {name: value for name, value in {**now["own"], **changes, "version": now["version"]}.items() if value is not None}
        return http_json("PUT", url, kept, bearer_token=self.token)

    def run(self, act: dict[str, Any], key: str) -> tuple[int, Any]:
        code, body = self.step(act, key)
        for _ in range(10):  # An earlier change to the same shift can still be finishing
            if not isinstance(body, dict) or body.get("reasonCode") != "TRY_AGAIN_SHORTLY":
                break
            time.sleep(1)
            code, body = self.step(act, key)
        return code, body

    def step(self, act: dict[str, Any], key: str) -> tuple[int, Any]:
        action, carer = act["action"], act.get("carerKey")
        if action == "choose_way":
            return self.settings(act["home"], way=act["way"])
        if action == "take_briefly":
            return self.take_briefly(act, key)

        booking = self.bookings[act["bookingKey"]]
        if action == "lower_pay":
            rate = self.shifts[act["bookingKey"]]["hourlyRate"] - 5
            return http_json("PUT", f"{self.urls.booking}/api/bookings/{booking}", {"updates": {"hourlyRate": rate}}, bearer_token=self.token)

        assert carer is not None
        pair, headers = (act["bookingKey"], carer), {"Idempotency-Key": key}
        if action == "submit_worked_hours":
            shift = self.shifts[act["bookingKey"]]
            hours = {"actualStartTime": shift["startTime"], "actualEndTime": shift["endTime"], "breakMinutes": 30}
            return http_json("POST", f"{self.urls.booking}/api/bookings/{booking}/worked-hours", hours, bearer_token=self.carer_token(carer))
        if action in {"invite", "invite_briefly"}:
            body: dict[str, Any] = {"bookingId": booking, "carerId": self.carers[carer], "message": "Could you help us with this shift?"}
            if action == "invite_briefly":
                body["expiresAt"] = format_utc_instant(datetime.now(timezone.utc) + timedelta(minutes=EXPIRES_SOON_MINUTES))
            return self.start(pair, http_json("POST", f"{self.urls.invitation}/api/invitations", body, bearer_token=self.token, extra_headers=headers, timeout=30))
        if action == "decline_invitation":
            return http_json("POST", f"{self.urls.invitation}/api/invitations/{self.started[pair]}/respond",
                             {"decision": "DECLINE", "reason": "I am away that day"}, bearer_token=self.carer_token(carer), extra_headers=headers)
        if action == "withdraw_invitation":
            return http_json("POST", f"{self.urls.invitation}/api/invitations/{self.started[pair]}/withdraw",
                             {"reason": "We found someone closer"}, bearer_token=self.token, extra_headers=headers)

        requests = f"{self.urls.orchestrator}/api/booking-orchestration/shift-requests"
        if action == "take":
            code, seen = http_json("GET", f"{self.urls.booking}/api/bookings/{booking}", bearer_token=self.token)
            if code != 200:
                return code, seen
            body = {"bookingId": booking, "termsVersion": seen["termsVersion"]}
            return self.start(pair, http_json("POST", requests, body, bearer_token=self.carer_token(carer), extra_headers=headers, timeout=30))
        if action == "withdraw_request":
            return http_json("POST", f"{requests}/{self.started[pair]}/withdraw", bearer_token=self.carer_token(carer), timeout=30)
        if action == "accept_request":
            return http_json("POST", f"{requests}/{self.started[pair]}/accept", bearer_token=self.token, timeout=30)
        if action == "decline_request":
            return http_json("POST", f"{requests}/{self.started[pair]}/decline", {"reason": "We found someone closer"}, bearer_token=self.token, timeout=30)
        raise RuntimeError(f"Unsupported action in plan: {action}")

    def take_briefly(self, act: dict[str, Any], key: str) -> tuple[int, Any]:
        """Shortens the home's hold for one request. The old value comes back even if taking the shift fails."""
        url = f"{self.urls.booking}/api/shift-settings?facilityId={self.org['facilities'][act['home']]['facilityId']}"
        code, before = http_json("GET", url, bearer_token=self.token)
        if code != 200:
            return code, before
        code, body = self.settings(act["home"], holdMinutes=EXPIRES_SOON_MINUTES)
        if code != 200:
            return code, body
        try:
            answer = self.step({**act, "action": "take"}, key)
        finally:
            code, body = self.settings(act["home"], holdMinutes=before["own"].get("holdMinutes"))
        return answer if code == 200 else (code, body)

    def start(self, pair: tuple[str, str], answer: tuple[int, Any]) -> tuple[int, Any]:
        if answer[0] in {200, 201}:
            self.started[pair] = str(answer[1]["id"])
        return answer

    def result(self) -> list[dict[str, Any]]:
        """Reads every stage back, so the list says what the service has and not what was planned."""
        found = []
        for stage in SNAPSHOT_STAGES:
            key = f"snap_{stage['key']}"
            if stage.get("requests") and self.requests_off:
                found.append({"stage": stage["key"], "title": stage["title"], "created": False})
                continue
            code, body = http_json("GET", f"{self.urls.booking}/api/bookings/{self.bookings[key]}", bearer_token=self.token)
            if code != 200 or body.get("status") != stage["status"]:
                raise RuntimeError(f"Snapshot '{stage['title']}' should be {stage['status']}: HTTP {code}, status "
                                   f"{body.get('status') if isinstance(body, dict) else None}")
            carers = list(dict.fromkeys(f"snap_rn_{number}" for _, number in stage.get("steps", ()) if number))
            found.append({
                "stage": stage["key"], "title": stage["title"], "created": True, "bookingId": self.bookings[key],
                "facility": stage["home"] + 1, "startTime": self.shifts[key]["startTime"], "carerKeys": carers,
            })
        return found


def print_stages(stages: list[dict[str, Any]], plan: dict[str, Any]) -> None:
    names = {c["key"]: f"{c['payload']['firstName']} {c['payload']['lastName']}" for c in plan["carers"]}
    print("\nShifts in every stage. In the web app, choose organisation 1, then sign in as the manager or a carer:")
    for stage in stages:
        if stage["created"]:
            print(f"  {stage['title']:<46} {stage['startTime'][:10]}  Manager, facility {stage['facility']}"
                  f"{'  ' if stage['carerKeys'] else ''}{', '.join(names[key] for key in stage['carerKeys'])}")
    missing = [stage["title"] for stage in stages if not stage["created"]]
    if missing:
        print("[WARN] Not created, because taking shifts is switched off: " + "; ".join(missing) + ".\n"
              "       Start booking-service with SHIFT_REQUESTS_ENABLED=true and run this again.", file=sys.stderr)


def check_services_health(urls: ServiceUrls, *, invitations: bool = False) -> None:
    targets = [
        ("dev-auth-server", f"{urls.auth}/actuator/health"),
        ("booking-service", f"{urls.booking}/actuator/health"),
        ("carer-service", f"{urls.carer}/actuator/health"),
        ("view-maintenance-service", f"{urls.view}/actuator/health"),
        ("read-api-service", f"{urls.read_api}/actuator/health"),
        ("read-api-service (/api/read/health)", f"{urls.read_api}/api/read/health"),
        ("booking-orchestration-service", f"{urls.orchestrator}/actuator/health"),
    ]
    if invitations:
        targets.append(("invitation-service", f"{urls.invitation}/actuator/health"))
    for name, health_url in targets:
        code, body = http_json("GET", health_url)
        if code != 200 or not isinstance(body, dict) or body.get("status") != "UP":
            raise RuntimeError(f"Service unhealthy: {name} (HTTP {code}): {redact_response_summary(body)}")


def execute_plan(plan: dict[str, Any], urls: ServiceUrls, *, verify: bool, poll_timeout_seconds: int) -> dict[str, Any]:
    check_services_health(urls, invitations="snapshot" in plan["scenarios"])

    # Mint one ORG_ADMIN token per synthetic organisation (never requesting internal:* scopes)
    org_tokens: dict[int, str] = {}
    for org in plan["organisations"]:
        org_idx = org["orgIndex"]
        fac_ids = [f["facilityId"] for f in org["facilities"]]
        req = build_token_request(
            sub=f"synth-admin-org-{org_idx}",
            roles=["ORG_ADMIN"],
            org_id=org["organisationId"],
            facility_ids=fac_ids,
        )
        org_tokens[org_idx] = mint_dev_token(urls.auth, req)

    created_carers: dict[str, str] = {}
    for entry in plan["carers"]:
        token = org_tokens[entry["orgIndex"]]
        code, body = http_json("POST", f"{urls.carer}/api/carers", entry["payload"], bearer_token=token)
        if code != 201 or not isinstance(body, dict) or "id" not in body:
            raise RuntimeError(
                f"Failed creating carer '{entry['key']}' (HTTP {code}): {redact_response_summary(body)}"
            )
        created_carers[entry["key"]] = str(body["id"])

    created_bookings: dict[str, str] = {}
    for entry in plan["bookings"]:
        token = org_tokens[entry["orgIndex"]]
        code, body = http_json("POST", f"{urls.booking}/api/bookings", entry["payload"], bearer_token=token)
        if code != 201 or not isinstance(body, dict) or "id" not in body:
            raise RuntimeError(
                f"Failed creating booking '{entry['key']}' (HTTP {code}): {redact_response_summary(body)}"
            )
        created_bookings[entry["key"]] = str(body["id"])

    org0_token = org_tokens[0]
    snapshot = SnapshotRunner(plan, urls, org0_token, created_carers, created_bookings)
    action_results: list[dict[str, Any]] = []
    done: list[dict[str, Any]] = []
    for idx, act in enumerate(plan["actions"]):
        action_name = act["action"]
        token = org_tokens[act.get("orgIndex", 0)]
        expected = act["expectedStatus"]
        idem_key = act.get("idempotencyKey") or f"synth-s{plan['seed']}-r{plan['runId']}-act-{idx:03d}"

        if act.get("needsRequests") and snapshot.requests_off:
            continue
        if act["scenario"] == "snapshot" and action_name != "assign":
            code, body = snapshot.run(act, idem_key)
            if action_name == "take" and isinstance(body, dict) and body.get("reasonCode") == "REQUESTS_OFF":
                snapshot.requests_off = True
                continue
        elif action_name == "assign":
            code, body = http_json(
                "POST",
                f"{urls.orchestrator}/api/booking-orchestration/assign-carer",
                {
                    "bookingId": created_bookings[act["bookingKey"]],
                    "carerId": created_carers[act["carerKey"]],
                },
                bearer_token=token,
                extra_headers={"Idempotency-Key": idem_key},
            )
        elif action_name == "pullout":
            code, body = http_json(
                "POST",
                f"{urls.orchestrator}/api/booking-orchestration/remove-carer",
                {
                    "bookingId": created_bookings[act["bookingKey"]],
                    "carerId": created_carers[act["carerKey"]],
                    "pulloutReason": "Synthetic lifecycle pullout",
                },
                bearer_token=token,
                extra_headers={"Idempotency-Key": idem_key},
            )
        elif action_name == "cancel":
            code, body = http_json(
                "POST",
                f"{urls.booking}/api/bookings/{created_bookings[act['bookingKey']]}/cancel",
                {"cancellationReason": "Synthetic lifecycle cancellation"},
                bearer_token=token,
            )
        elif action_name == "submit_worked_hours":
            shift = next(b["payload"] for b in plan["bookings"] if b["key"] == act["bookingKey"])
            code, body = http_json(
                "POST",
                f"{urls.booking}/api/bookings/{created_bookings[act['bookingKey']]}/worked-hours",
                {"actualStartTime": shift["startTime"], "actualEndTime": shift["endTime"], "breakMinutes": 30},
                bearer_token=token,
            )
        elif action_name == "complete":
            code, body = http_json(
                "POST",
                f"{urls.booking}/api/bookings/{created_bookings[act['bookingKey']]}/complete",
                None,
                bearer_token=token,
            )
        elif action_name == "suspend_carer":
            code, body = http_json(
                "PUT",
                f"{urls.carer}/api/carers/{created_carers[act['carerKey']]}/status",
                {"status": "SUSPENDED", "reason": "Synthetic edge-case compliance hold"},
                bearer_token=token,
            )
        else:
            raise RuntimeError(f"Unsupported action in plan: {action_name}")

        if code != expected:
            raise RuntimeError(
                f"Scenario '{act['scenario']}' action '{action_name}' expected HTTP {expected}, "
                f"got HTTP {code}: {redact_response_summary(body)}"
            )
        done.append(act)
        action_results.append({
            "scenario": act["scenario"],
            "action": action_name,
            "expectedStatus": expected,
            "actualStatus": code,
        })

    verification_summary: dict[str, Any] = {"ran": False}
    if verify:
        verification_summary = verify_projections(
            urls=urls,
            org0_token=org0_token,
            created_carers=created_carers,
            created_bookings=created_bookings,
            poll_timeout_seconds=poll_timeout_seconds,
        )

    # Manifest strictly omits tokens and personal contact details
    return {
        "seed": plan["seed"],
        "runId": plan["runId"],
        "baseTimeUtc": plan["baseTimeUtc"],
        "platformCatchmentRadiusMiles": plan["platformCatchmentRadiusMiles"],
        "scenarios": plan["scenarios"],
        "organisations": [
            {
                "orgIndex": o["orgIndex"],
                "organisationId": o["organisationId"],
                "facilityIds": [f["facilityId"] for f in o["facilities"]],
            }
            for o in plan["organisations"]
        ],
        "carers": created_carers,
        "bookings": created_bookings,
        "actions": action_results,
        "assigned": count_booked(done),
        "stages": snapshot.result() if "snapshot" in plan["scenarios"] else [],
        "verification": verification_summary,
    }


def read_eligible_shift_ids(read_api_url: str, carer_id: str, token: str) -> set[str] | None:
    """Reads every page, because repeated runs with one seed add shifts to the same organisations."""
    ids: set[str] = set()
    page = 0
    while True:
        code, body = http_json(
            "GET",
            f"{read_api_url}/api/read/carer/{carer_id}/eligible-shifts?size=100&page={page}",
            bearer_token=token,
        )
        if code != 200 or not isinstance(body, dict) or not isinstance(body.get("content"), list):
            return None
        ids.update(str(item["bookingId"]) for item in body["content"] if "bookingId" in item)
        if not body["content"] or body.get("last", True):
            return ids
        page += 1


def verify_projections(
    *,
    urls: ServiceUrls,
    org0_token: str,
    created_carers: dict[str, str],
    created_bookings: dict[str, str],
    poll_timeout_seconds: int,
) -> dict[str, Any]:
    """Polls read-api-service with bounded timeout, verifying positive controls, D-17 exclusions, and 404 semantics."""
    # Verify missing projection returns 404 Not Found (RM-23 / #36)
    missing_id = str(uuid.uuid4())
    missing_code, _ = http_json(
        "GET",
        f"{urls.read_api}/api/read/carer/{missing_id}/eligible-shifts?size=100",
        bearer_token=org0_token,
    )
    if missing_code != 404:
        raise RuntimeError(f"Expected HTTP 404 for unknown carer projection, got HTTP {missing_code}")

    rn_primary = created_carers["ctrl_rn_primary"]
    rn_narrow = created_carers["ctrl_rn_narrow_radius"]
    hca_ctrl = created_carers["ctrl_hca"]
    visa_none = created_carers["ctrl_visa_ineligible"]
    oxford_rn = created_carers["ctrl_oxford_rn"]

    london_rn_shift = created_bookings["ctrl_london_rn_open"]
    watford_rn_shift = created_bookings["ctrl_watford_rn_open"]
    london_hca_shift = created_bookings["ctrl_london_hca_open"]
    oxford_rn_shift = created_bookings["ctrl_oxford_rn_open"]

    deadline = time.monotonic() + poll_timeout_seconds
    while time.monotonic() < deadline:
        ids_p, ids_n, ids_h, ids_v, ids_o = (
            read_eligible_shift_ids(urls.read_api, carer_id, org0_token)
            for carer_id in (rn_primary, rn_narrow, hca_ctrl, visa_none, oxford_rn)
        )
        if ids_p is not None and ids_n is not None and ids_h is not None and ids_v is not None and ids_o is not None:
            if (
                # Primary London RN matches London + Watford (~15.3mi), excludes Oxford (>50mi) & HCA
                london_rn_shift in ids_p
                and watford_rn_shift in ids_p
                and oxford_rn_shift not in ids_p
                and london_hca_shift not in ids_p
                # Narrow-radius London RN (10mi) matches London (positive control), soft-excluded from Watford (~15.3mi)
                and london_rn_shift in ids_n
                and watford_rn_shift not in ids_n
                # HCA matches HCA shift (positive control), excluded from RN shifts
                and london_hca_shift in ids_h
                and london_rn_shift not in ids_h
                # Oxford RN matches Oxford shift (positive control), hard-excluded from London shifts (>50mi)
                and oxford_rn_shift in ids_o
                and london_rn_shift not in ids_o
                # WorkAuthorization.NONE carer has projected CarerData (200) with 0 eligible shifts
                and len(ids_v) == 0
            ):
                return {
                    "ran": True,
                    "passed": True,
                    "missingProjectionStatus": missing_code,
                    "verifiedPositiveControls": [
                        "ctrl_rn_primary",
                        "ctrl_rn_narrow_radius",
                        "ctrl_hca",
                        "ctrl_oxford_rn",
                        "ctrl_visa_ineligible",
                    ],
                }
        time.sleep(0.5)

    raise RuntimeError(
        f"Read API projections did not converge with expected positive controls within {poll_timeout_seconds}s"
    )


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Deterministic, loopback-only, auth-aware synthetic data generator for Sanitas (#114)"
    )
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--run-id",
        default=None,
        help="Optional run suffix for unique emails & idempotency keys across repeated runs (auto-generated for live runs)",
    )
    parser.add_argument("--organisations", type=int, default=2)
    parser.add_argument("--facilities-per-org", type=int, default=2)
    parser.add_argument("--carers", type=int, default=40)
    parser.add_argument("--bookings", type=int, default=100)
    parser.add_argument(
        "--assigned",
        type=int,
        default=None,
        help="Shifts that end up with a carer booked, in the assignments scenario (default: 30%% of --bookings)",
    )
    parser.add_argument(
        "--scenario",
        action="append",
        choices=[*VALID_SCENARIOS, "all"],
        help="Scenario(s) to execute (repeatable; defaults to all scenarios)",
    )
    parser.add_argument("--booking-url", default="http://127.0.0.1:8001")
    parser.add_argument("--carer-url", default="http://127.0.0.1:8002")
    parser.add_argument("--view-url", default="http://127.0.0.1:8003")
    parser.add_argument("--read-api-url", default="http://127.0.0.1:8004")
    parser.add_argument("--orchestrator-url", default="http://127.0.0.1:8005")
    parser.add_argument("--invitation-url", default="http://127.0.0.1:8006")
    parser.add_argument("--auth-url", default="http://127.0.0.1:8009")
    parser.add_argument("--base-time", default=None, help="Optional UTC ISO-8601 anchor date (e.g. 2027-05-01T00:00:00Z)")
    parser.add_argument("--dry-run", action="store_true", help="Print deterministic plan summary without writing")
    parser.add_argument("--verify", action="store_true", help="Poll read-api-service to verify projected state")
    parser.add_argument("--poll-timeout-seconds", type=int, default=30)
    parser.add_argument("--yes", action="store_true", help="Skip interactive confirmation before writing to localhost")
    parser.add_argument("--output", default=None, help="Write JSON manifest (IDs & expectations, no tokens) to file")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    try:
        urls = ServiceUrls(
            booking=ensure_loopback_url(args.booking_url),
            carer=ensure_loopback_url(args.carer_url),
            view=ensure_loopback_url(args.view_url),
            read_api=ensure_loopback_url(args.read_api_url),
            orchestrator=ensure_loopback_url(args.orchestrator_url),
            auth=ensure_loopback_url(args.auth_url),
            invitation=ensure_loopback_url(args.invitation_url),
        )
        anchor = parse_base_time(args.base_time)
        two_days_ago = datetime.now(timezone.utc).date() - timedelta(days=2)
        completion_day = None if args.dry_run else datetime(
            two_days_ago.year, two_days_ago.month, two_days_ago.day, tzinfo=timezone.utc
        )
        run_id = normalize_run_id(args.run_id, dry_run=args.dry_run)
        plan = build_plan(
            seed=args.seed,
            run_id=run_id,
            organisations=args.organisations,
            facilities_per_org=args.facilities_per_org,
            carers=args.carers,
            bookings=args.bookings,
            assigned=args.assigned,
            scenarios=args.scenario,
            base_time=anchor,
            completion_day=completion_day,
        )
    except ValueError as exc:
        print(f"[FAIL] Invalid configuration: {exc}", file=sys.stderr)
        return 1

    summary = {
        "seed": plan["seed"],
        "runId": plan["runId"],
        "baseTimeUtc": plan["baseTimeUtc"],
        "platformCatchmentRadiusMiles": plan["platformCatchmentRadiusMiles"],
        "scenarios": plan["scenarios"],
        "counts": {
            "organisations": len(plan["organisations"]),
            "facilities": sum(len(o["facilities"]) for o in plan["organisations"]),
            "carers": len(plan["carers"]),
            "bookings": len(plan["bookings"]),
            "assigned": count_booked(plan["actions"]),
            "actions": len(plan["actions"]),
        },
    }

    wanted = plan["assignedWanted"]
    if wanted is not None and summary["counts"]["assigned"] != wanted:
        print(
            f"[WARN] {summary['counts']['assigned']} shifts will have a carer booked, not {wanted}. "
            "The fixed scenarios always book a few; for more, raise --carers so that someone fits every shift.",
            file=sys.stderr,
        )

    if args.dry_run:
        print(json.dumps(summary, indent=2))
        if args.output:
            Path(args.output).write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        return 0

    if not args.yes:
        print("Target loopback services:")
        print(f"  auth={urls.auth} booking={urls.booking} carer={urls.carer} "
              f"orchestrator={urls.orchestrator} read_api={urls.read_api}")
        print(f"Plan: {json.dumps(summary['counts'])} scenarios={plan['scenarios']}")
        answer = input("Proceed writing synthetic records to localhost? [y/N]: ").strip().lower()
        if answer not in {"y", "yes"}:
            print("Aborted by user.")
            return 1

    try:
        manifest = execute_plan(plan, urls, verify=args.verify, poll_timeout_seconds=args.poll_timeout_seconds)
    except RuntimeError as exc:
        print(f"[FAIL] {exc}", file=sys.stderr)
        return 1

    if args.output:
        Path(args.output).write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    print(
        f"[OK] Generated {len(manifest['carers'])} carers, {len(manifest['bookings'])} bookings "
        f"({manifest['assigned']} with a carer booked), "
        f"{len(manifest['actions'])} scenario actions (seed={manifest['seed']}, verify={manifest['verification'].get('ran', False)})."
    )
    if manifest["stages"]:
        print_stages(manifest["stages"], plan)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
