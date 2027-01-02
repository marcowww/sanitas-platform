# Healthcare Staffing CQRS Platform - API Integration Summary

## Overview
This document provides a comprehensive API reference for integrating with the Healthcare Staffing CQRS platform. The system follows a strict CQRS architecture with separate read and write operations distributed across multiple microservices.

## Service Architecture

### Write & Orchestration Services (Command Side)
- **Booking Service**: Port 8001 - `/api/bookings`, `/api/shift-requests`, `/api/invitation-locks`, `/api/shift-settings`
- **Carer Service**: Port 8002 - `/api/carers`
- **Booking Orchestration Service**: Port 8005 - `/api/booking-orchestration`
- **Invitation Service**: Port 8006 - `/api/invitations`

### Read Services (Query Side)
- **Read API Service**: Port 8004 - `/api/read`

### Local Development Identity Provider (`local` profile only)
- **Dev Auth Server**: Port 8009 (`127.0.0.1` loopback only, requires `--spring.profiles.active=local`) - OIDC discovery, `/oauth2/jwks`, `/oauth2/token`, `/dev/tokens`

## Base URLs
```
Booking Service:               http://127.0.0.1:8001
Carer Service:                 http://127.0.0.1:8002
Read API Service:              http://127.0.0.1:8004
Booking Orchestration Service: http://127.0.0.1:8005
Invitation Service:            http://127.0.0.1:8006
Dev Auth Server (local only):  http://127.0.0.1:8009
```

---

## 🏥 Booking Management API (Write Operations)

### Create Booking
```http
POST /api/bookings
Content-Type: application/json

{
  "facilityId": "uuid",
  "shift": "Day Shift",
  "startTime": "2027-08-20T09:00:00Z",
  "endTime": "2027-08-20T17:00:00Z",
  "grade": "RN",
  "hourlyRate": 35.00,
  "location": "London",
  "specialRequirements": "ICU experience required",
  "requiredQualifications": ["BLS", "First Aid"]
}
```

**Response**: `201 Created`
```json
{
  "id": "uuid",
  "facilityId": "uuid",
  "shift": "Day Shift",
  "startTime": "2027-08-20T09:00:00Z",
  "endTime": "2027-08-20T17:00:00Z",
  "grade": "RN",
  "hourlyRate": 35.00,
  "location": "London",
  "specialRequirements": "ICU experience required",
  "requiredQualifications": ["BLS", "First Aid"],
  "status": "OPEN",
  "createdAt": "2025-08-19T10:30:00"
}
```

### Update Booking
```http
PUT /api/bookings/{bookingId}
Content-Type: application/json

{
  "updates": {
    "shift": "Day Shift",
    "startTime": "2027-08-20T09:00:00Z",
    "endTime": "2027-08-20T17:00:00Z",
    "location": "Manchester",
    "grade": "HCA",
    "hourlyRate": 32.00,
    "specialRequirements": "ICU experience preferred",
    "requiredQualifications": ["First Aid", "Manual Handling"]
  },
  "modificationReason": "Client requirements changed"
}
```

**Response**: `200 OK` (Returns updated `BookingResponse`)

- **State guard**: Only permitted while the booking is `OPEN` or `HELD`. Attempting to update a `BOOKED`, `CANCELLED`, or `COMPLETED` booking returns `409 Conflict`.
- **Waiting carers**: changing the time, place, grade, qualifications or shift type, or lowering the pay, raises `termsVersion` and closes the requests of waiting carers. Notes and higher pay do not.
- **Time validation**: `startTime` and `endTime` may be updated independently or together, provided the resulting `endTime` is strictly after `startTime` (`400 Bad Request` otherwise).
- **Hourly rate**: Use a JSON number with at most two non-zero decimal places and at most 38 digits including the two decimal places (`400 Bad Request` otherwise).
- **Consumer-first rollout**: Read projections update asynchronously and may lag or fail. When upgrading an existing deployment, deploy `view-maintenance-service` **before** `booking-service` and `carer-service` emit numeric `hourlyRate`, `startTime`/`endTime`, `BookingCompleted`, `BookingCancelled.previouslyAssignedCarerId`, or carer `status` updates; older consumers ignore status/time changes or fail to deserialize `BookingCompleted`.

### Assign Carer to Booking
```http
POST /api/bookings/{bookingId}/book
Content-Type: application/json

{
  "carerId": "uuid",
  "bookedBy": "scheduler@hospital.com"
}
```

**Response**: `204 No Content` (Only permitted when booking status is `OPEN`; returns `409 Conflict` from `BOOKED`, `CANCELLED`, or `COMPLETED`, or on concurrent optimistic-locking modification. While carers wait for an answer on the shift, a manager gets `409 CARERS_WAITING` and a carer `409 SHIFT_NOT_OPEN`. Supports optional `Idempotency-Key` header — `1-128` chars of `[A-Za-z0-9._:-]` — for safe retry replay without duplicate events; reusing a key with different parameters returns `409 Conflict`, and the key is stored as the booking's `assignment_token`.)

### Cancel Booking
```http
POST /api/bookings/{bookingId}/cancel
Content-Type: application/json

{
  "cancellationReason": "Shift no longer required",
  "cancelledBy": "manager@hospital.com"
}
```

**Response**: `204 No Content` (Permitted from `OPEN`, `HELD` or `BOOKED`, closing the requests of waiting carers; returns `409 Conflict` from `CANCELLED` or `COMPLETED`, and `409` with `reasonCode: "TIMESHEET_ALREADY_SUBMITTED"` once worked hours are recorded. Clears `assignedCarerId` on the booking record and preserves `previouslyAssignedCarerId` on the emitted `BookingCancelled` event for downstream reconciliation.)

### Carer Pullout
```http
POST /api/bookings/{bookingId}/pullout
Content-Type: application/json

{
  "carerId": "uuid",
  "pulloutReason": "Family emergency",
  "pulloutBy": "carer@example.com"
}
```

**Response**: `204 No Content` (Only permitted when booking status is `BOOKED` and `carerId` matches `assignedCarerId`; returns `409 Conflict` otherwise, with `reasonCode: "TIMESHEET_ALREADY_SUBMITTED"` once worked hours are recorded. Transitions the booking back to `OPEN` and clears `assignedCarerId` and `assignment_token`. Supports optional `Idempotency-Key` for safe retry replay and optional `X-Assignment-Token` to guard rollback compensation against undoing a newer assignment for the same carer.)

### Submit Worked Hours
```http
POST /api/bookings/{bookingId}/worked-hours
Content-Type: application/json

{
  "actualStartTime": "2027-05-01T08:00:00Z",
  "actualEndTime": "2027-05-01T16:15:00Z",
  "breakMinutes": 30,
  "notes": "Stayed for handover"
}
```

**Response**: `200 OK` (`BookingResponse` with `timesheetStatus: "SUBMITTED"` and server-computed `workedHours`, two decimal places; the booking stays `BOOKED`)

- Callers: the assigned `CARER`, or a `FACILITY_MANAGER` / `ORG_ADMIN` within scope. Times are UTC ISO-8601 strings; `notes` is optional (500 characters; avoid personal data).
- `400`: `actualEndTime` not after `actualStartTime` or in the future, more than 24 hours, or a break that is negative or not shorter than the worked time.
- `409`: booking not `BOOKED`, shift not started yet, or a manager replacing someone else's submission (adjust it at completion instead).
- The carer can resubmit until the booking is completed. No Kafka event is emitted.
- Once hours are recorded, pullout and cancel return `409` `TIMESHEET_ALREADY_SUBMITTED`. There is no API to withdraw a submission.

### Complete Booking
```http
POST /api/bookings/{bookingId}/complete
Content-Type: application/json

{
  "breakMinutes": 45,
  "adjustmentReason": "Break was 45 minutes"
}
```

**Response**: `200 OK` (Returns updated `BookingResponse` with `status: "COMPLETED"` and preserved `assignedCarerId`; only permitted from `BOOKED`, returning `409 Conflict` otherwise. Emits `BookingCompleted` so read projections remove the completed shift.)

Completion confirms the worked hours (`timesheetStatus: "CONFIRMED"`) and requires a `FACILITY_MANAGER` or `ORG_ADMIN`. It returns `409` before the shift's `startTime`.

- After a submission the body is optional. Omitted values keep what was submitted; changing times, break or existing notes requires `adjustmentReason`. The original values are not kept.
- A bodyless request confirms whatever is stored at that moment. A client that showed the manager specific values should send them, so a later resubmission is rejected (no `adjustmentReason`) instead of silently confirmed.
- With no submission, `actualStartTime`, `actualEndTime` and `breakMinutes` are required.
- Bookings completed before migration `V8` stay at `timesheetStatus: "NONE"`.

### Get Booking Details
```http
GET /api/bookings/{bookingId}
```

**Response**: `200 OK` (Returns booking object)

### Get All Bookings (Paginated)
```http
GET /api/bookings?page=0&size=20
GET /api/bookings?status=BOOKED&assignedToMe=true
```

Optional filters narrow the caller's existing scope, never widen it: `status` (`OPEN`, `HELD`, `BOOKED`, `COMPLETED`, `CANCELLED`); `assignedToMe` (needs a `carer_id` claim, otherwise `400`); `assignedCarerId` (`FACILITY_MANAGER` / `ORG_ADMIN` only, otherwise `403`).

Every booking response also carries `timesheetStatus` (`NONE`, `SUBMITTED`, `CONFIRMED`), `actualStartTime`, `actualEndTime`, `breakMinutes`, `workedHours`, `timesheetNotes`, `timesheetAdjustmentReason` and the submitted/confirmed actor and time. A `CARER` receives a timesheet actor only when it is themselves.

**Response**: `200 OK` (Returns a paginated `PageResponse<BookingResponse>` envelope; `page >= 0`, `1 <= size <= 100`, sorted by `createdAt DESC, id ASC`)
```json
{
  "content": [
    {
      "id": "uuid",
      "facilityId": "uuid",
      "shift": "Day Shift",
      "status": "OPEN"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### Carers Taking Shifts (`#80`)

`booking-service` decides who gets a shift when carers ask for it. **Switched off by default**
(`SHIFT_REQUESTS_ENABLED=false`): new requests get `409 REQUESTS_OFF`. `invitation-service` coordinates
invitation locks (Step 3), and `booking-orchestration-service` orchestrates shift-request flows and runs
the scheduled repair job (Step 4).

Each care home chooses a way:

- **`HOLD`** (default): the first carer holds the shift (`HELD`) with their time reserved, until a manager answers.
- **`APPLY`**: several carers wait, without their time being reserved, and a manager chooses one.
- **`OFF`**: carers can't ask.

Requests and invitations never wait on the same shift. A declined carer can't ask again unless the
terms change or they were declined only to invite someone.

#### Settings
```http
GET /api/shift-settings?facilityId=
PUT /api/shift-settings?facilityId=
Content-Type: application/json

{ "way": "HOLD", "holdMinutes": 720, "version": 3 }
```

`ORG_ADMIN`, or `FACILITY_MANAGER` for their own care homes. Without `facilityId` it is the
organisation's defaults (`ORG_ADMIN` only to change). `PUT` replaces all values; one that is left out
is inherited. Send the `version` you read (leave it out the first time): `409` if someone saved in
between. Changes only affect new requests, and a shift with waiting carers keeps its way.

| Setting | Default | Allowed |
|---|---|---|
| `way` | `HOLD` | `HOLD`, `APPLY`, `OFF` |
| `holdMinutes` | 720 | 15–2880 |
| `shortNoticeHoldMinutes` (shift starts within 24 hours) | 60 | 15–720 |
| `applicationMinutes` | 2880 | 60–20160 |
| `latestMinutesBeforeStart` | 15 | 15–2880 |
| `maxApplicantsPerShift` | 20 | 1–50 |
| `maxWaitingPerCarer` (organisation only) | 1 | 1–5 |

#### Reading requests
```http
GET /api/shift-requests?bookingId=&facilityId=&state=&page=0&size=20
GET /api/shift-requests/{requestId}
GET /api/shift-requests/options?bookingId=
```

Carers see their own requests, managers those of their care homes. `state` is `WAITING`, `CHOSEN`,
`ACCEPTED`, `DECLINED`, `WITHDRAWN`, `EXPIRED` or `CLOSED`. Only managers see `endedBy` and
`declinedToInvite`. `options` (`CARER`) says whether this carer can ask for the shift, in which way
and until when they would wait, or the `reasonCode` why not.

#### Public orchestrator endpoints (Carers & Managers)
```http
POST /api/booking-orchestration/shift-requests
POST /api/booking-orchestration/shift-requests/{requestId}/withdraw
POST /api/booking-orchestration/shift-requests/{requestId}/accept
POST /api/booking-orchestration/shift-requests/{requestId}/decline
```

- **Take / apply (`POST /api/booking-orchestration/shift-requests`, `CARER`, optional `Idempotency-Key`):** takes `{ "bookingId", "termsVersion", "carerId?" }` (`carerId` defaults to the caller's `carer_id` claim and fails with `403` on mismatch). Runs D-17 hard eligibility and overlap preflight (rejecting with `409 SHIFT_TERMS_CHANGED` if `termsVersion` is higher than the loaded shift's version), creates/resumes the request in `booking-service`, and for `HOLD` blocks the carer's time in `carer-service` with `X-Assignment-Token` before confirming `reserve` (closing on definite overlap/ineligibility, mapping an ambiguous `carer-service` lock timeout `409` to `503 TRY_AGAIN_SHORTLY`, and verifying state before removing its own tokenised block if `reserve` is refused). Returns `200 OK` with the `ShiftRequestResponse` shape.
- **Withdraw (`POST /api/booking-orchestration/shift-requests/{requestId}/withdraw`, `CARER`):** ends the request as `WITHDRAWN` and releases the carer's reserved block immediately (best-effort; repair job retries on failure). Returns `200 OK`.
- **Accept (`POST /api/booking-orchestration/shift-requests/{requestId}/accept`, `ORG_ADMIN`/`FACILITY_MANAGER`):** checks carer & shift eligibility against owning services before choosing or confirming so unreachable services leave the shift untouched; for `HOLD`, closes as `NOT_ELIGIBLE` and releases time on definite ineligibility (failing honestly if `/end` fails) then confirms the booking; for `APPLY`, chooses the applicant, closes as `NOT_ELIGIBLE` if ineligible, otherwise blocks their time with `X-Assignment-Token` and confirms the booking. Returns `200 OK`.
- **Decline (`POST /api/booking-orchestration/shift-requests/{requestId}/decline`, `ORG_ADMIN`/`FACILITY_MANAGER`):** optional body `{ "reason?" }` (max 500 chars, never logged), ends as `DECLINED`, and releases any reserved block immediately (best-effort). Returns `200 OK`.
- **Fallback response shape:** all 4 endpoints perform a trailing read of `GET /api/shift-requests/{id}` after the write commits. If that trailing read fails, the orchestrator still returns `200 OK` built from the committed ticket, where **only** `id`, `bookingId`, `carerId`, `way`, `state`, `deadline`, `startTime`, `endTime`, `beingReserved`, and `attempt` are guaranteed to be filled (`termsVersion` and other trailing-read fields are `null`).
- **Scheduled repair job:** runs every 30s (`sanitas.shift-requests.repair-poll-interval-ms`, toggleable via `sanitas.shift-requests.repair-job.enabled`) using `internal:reconcile` to repair requests stuck in `RESERVING` for 60s before releasing their tokenised block and marking them `RELEASED`.

#### Steps for the orchestrator
All need the user's token and `X-Service-Authorization` with `internal:orchestrate`. They answer with
the request's `state`, `timeState`, `attempt`, `assignmentToken` and, when time must be released,
`releaseNotBefore`.

| `POST /api/shift-requests…` | Who | What it does |
|---|---|---|
| (no suffix) `{ bookingId, carerId, termsVersion }` | carer | Asks for the shift. Optional `Idempotency-Key`. With `HOLD` the next step is to block the carer's time with `assignmentToken` |
| `/{id}/reserve` `{ attempt }` | carer | The time is blocked: the hold is complete |
| `/{id}/choose` | manager | `APPLY`: picks this carer, before blocking their time |
| `/{id}/confirm` `{ attempt }` | manager | Books the carer and closes the other requests |
| `/{id}/end` `{ ending, attempt?, reason? }` | carer: `WITHDRAWN`; manager: `DECLINED`; `NOT_AVAILABLE` and `NOT_ELIGIBLE`: see below | Ends the request, and reopens the shift if it was held for this carer. A decline gets `TRY_AGAIN_SHORTLY` while the carer's time is still being reserved |
| `/{id}/released` `{ attempt }` | either, or the repair job | The carer's time is free again |

`NOT_AVAILABLE` and `NOT_ELIGIBLE` need the `attempt`, and report what came out while blocking the
carer's time: with the carer's token for a `HOLD`, with the manager's for an `APPLY`, after `choose`. At any
other moment they get `REQUEST_NOT_WAITING`. A manager can also report `NOT_ELIGIBLE` when they accept a
shift that is held, and gets `TRY_AGAIN_SHORTLY` while the carer's time is still being reserved.

The repair job uses `GET /api/shift-requests/unfinished` and `POST /api/shift-requests/{id}/repair`
with its own `internal:reconcile` token. A step that was interrupted counts as unfinished after 60 seconds.

#### Locks for invitations
```http
PUT  /api/invitation-locks/{invitationId}           { bookingId, carerId, expiresAt, termsVersion, declineWaiting? }
POST /api/invitation-locks/{invitationId}/release   { bookingId, carerId }
```

Only for `invitation-service` (`internal:invitation-lock`): `PUT` with the manager's token as well, or
alone for invitations from before locks existed (without `termsVersion`); `release` always alone.
Both can be repeated safely. Locks also work while requests are switched off.

**`409` reason codes:** `REQUESTS_OFF`, `SHIFT_NOT_OPEN`, `SHIFT_NOT_AVAILABLE_NOW` (held, or someone is
invited), `SHIFT_TERMS_CHANGED`, `REQUEST_TOO_LATE`, `REQUEST_LIMIT_REACHED`, `APPLICANT_LIMIT_REACHED`,
`REQUEST_DECLINED_BEFORE`, `REQUEST_NOT_WAITING`, `REQUEST_EXPIRED`, `CARERS_WAITING`,
`INVITATION_NOT_PENDING`, `INVITATION_EXPIRED`, and `TRY_AGAIN_SHORTLY` (something else is being finished for this shift).

**`503` with `TRY_AGAIN_SHORTLY`** can come from every write in `booking-service`: the shift's row was
busy for more than 3 seconds. That call changed nothing, but an earlier one may have, so this is not a
refusal. Repeat it with the same `Idempotency-Key`.

---

## 👨‍⚕️ Carer Management API (Write Operations)

### Create Carer
```http
POST /api/carers
Content-Type: application/json

{
  "firstName": "John",
  "lastName": "Smith",
  "email": "john.smith@example.com",
  "phone": "+44123456789",
  "location": "London",
  "grade": "RN",
  "qualifications": ["BLS", "First Aid", "ICU"],
  "visaStatus": "CITIZEN",
  "maxTravelDistance": 50
}
```

**Response**: `201 Created`
```json
{
  "id": "uuid",
  "firstName": "John",
  "lastName": "Smith",
  "email": "john.smith@example.com",
  "phone": "+44123456789",
  "location": "London",
  "grade": "RN",
  "qualifications": ["BLS", "First Aid", "ICU"],
  "visaStatus": "CITIZEN",
  "maxTravelDistance": 50,
  "createdAt": "2025-08-19T10:30:00"
}
```

### Update Carer
```http
PUT /api/carers/{carerId}
Content-Type: application/json

{
  "updates": {
    "grade": "Senior RN",
    "qualifications": ["BLS", "First Aid", "ICU", "Advanced Life Support"],
    "maxTravelDistance": 75
  },
  "updateReason": "Qualification upgrade completed"
}
```

**Response**: `200 OK` (Returns updated carer object)

### Update Carer Status
```http
PUT /api/carers/{carerId}/status
Content-Type: application/json

{
  "status": "SUSPENDED",
  "reason": "Compliance review pending"
}
```

**Response**: `200 OK` (Returns updated `CarerResponse`; allowed values: `ACTIVE`, `INACTIVE`, `SUSPENDED`. Also supported via `updates.status` on `PUT /api/carers/{carerId}`.)

- **Availability rules**: Non-`ACTIVE` carers cannot have new availability blocks created (`409 Conflict` from `PUT /api/carers/{carerId}/availability/block`), while unblocking existing availability blocks remains permitted so pullout and cancellation cleanup can complete. Both block and unblock endpoints accept an optional `Idempotency-Key` header (`1-128` chars of `[A-Za-z0-9._:-]`) backed by `carer_idempotency_records` for safe retry replay (`409 Conflict` on key reuse with different parameters). Both also accept an optional `X-Assignment-Token` header (`1-128` chars of the same set) that identifies the reservation a block belongs to: an unblock with a token releases only the block created with that token and returns `404 Not Found` for any other block, an unblock without a token releases the block whatever its token, and a replayed block call with a token returns `409 Conflict` once that block is no longer held. The orchestrator sends `X-Assignment-Token` for both shift-request blocks/unblocks and existing `assign-carer` block/rollback paths (`#80`). Availability windows use half-open `[startTime, endTime)` semantics (back-to-back shifts where one ends exactly when the next starts are allowed), serialized per carer row (bounded by `lock_timeout=3s` / `statement_timeout=4s`, returning `409 Conflict` on lock timeout, overlap, or concurrent modification) and enforced by a PostgreSQL `EXCLUDE USING gist` constraint. Avoid mixed-version `booking-service`/`carer-service` writer pools during `V3`/`V4`/`V5` rollout so older writers cannot bypass `@Version`, row locking, or idempotency records.
- **Orchestrated assignment (`POST /api/booking-orchestration/assign-carer` & `POST /api/booking-orchestration/remove-carer`)**: Assignment requires only `{ "bookingId", "carerId" }` (`bookedBy` is optional and ignored) and is restricted to `ORG_ADMIN`/`FACILITY_MANAGER`: a direct `CARER` call returns `403` unless it carries an `internal:invitation-assign` service token (accepting an invitation is not implemented yet, `#40`). Before booking, the orchestrator checks D-17 hard eligibility and availability, returning `409` with `SHIFT_NOT_OPEN`, `CARER_NOT_ELIGIBLE` or `CARER_UNAVAILABLE_OVERLAP`; after blocking, it re-reads the booking and releases the block with `409 SHIFT_NOT_OPEN` if the assignment has ended. A replay of a committed assignment does not repeat the eligibility check. Optional legacy `startTime`/`endTime` fields are accepted and ignored (including range validation). Both endpoints accept an optional `Idempotency-Key` header (`1-96` chars of `[A-Za-z0-9._:-]`; generated automatically if omitted) and derive deterministic sub-operation keys (`:book`, `:block`, `:pullout`, `:unblock`, `:rollback-unblock`, `:rollback-pullout`, `:rollback-book`). Downstream `5xx`/`408`/`429`/timeout errors are retried up to 3 attempts and recorded by Resilience4j circuit breakers; business `4xx` rejections are never retried and never trip circuit breakers.
  - **Idempotent replay semantics & limits:** Replaying a previously committed `Idempotency-Key` on write services returns `204 No Content` as a replay of that previously accepted request (without re-checking subsequent state changes and without re-emitting Kafka events — atomic event publication requires the transactional outbox in `#1`, and key retention/pruning is tracked with `#9`/`#66`). At the orchestrator, client-supplied `Idempotency-Key` values are **single-use once a phase commits and compensates**: after any failed/compensated orchestration (`409` or `5xx`), callers must generate a fresh `Idempotency-Key` for a new attempt (re-sending the same key replays the original `:book` record without re-booking and returns `409 Conflict` when the booking is re-read; full client-keyed saga replay belongs to `#9`).
  - **Uncertain-outcome & compensation semantics:** During assignment, uncertain Phase 1 `5xx`/timeout failures attempt a tokenized cleanup `pulloutCarer` (`X-Assignment-Token`), and uncertain Phase 2 `5xx`/timeout failures attempt a cleanup `unblockAvailability` (`204` or `404`) before tokenized rollback; any failed cleanup surfaces `500` with `outcome=UNKNOWN`. During removal, `unblockAvailability` returning `404` is treated as satisfied (`200 OK`, no re-book), while uncertain `5xx`/timeout failures on Phase 1 pullout or Phase 2 unblock surface `500` with `outcome=UNKNOWN` without blindly re-booking. Known pre-pilot boundaries tracked in `#9` (`RM-11`): a cleanup `409` cannot prevent a still-in-flight timed-out `/book` from committing after cleanup, `carer-service` `404` covers both missing carer and missing block, and `carer-service` lock-timeout `409` is treated as non-retryable per `#8`. Retries do not make cross-service orchestration atomic.
- **Consumer-first rollout & cache upgrade**: Deploy `view-maintenance-service` before enabling status changes so `CarerUpdated` status changes update projections while preserving `CarerData` and existing `BOOKED` shifts. Legacy Redis `CarerData` entries without a `status` field default to `ACTIVE` (explicit `null` is rejected as ineligible), while write-side `blockAvailability` always enforces authoritative PostgreSQL `Carer.status`. If pre-existing database rows were manually set to `INACTIVE`/`SUSPENDED` out-of-band, flush Redis projections until automated rebuild/backfill lands.

### Block and Unblock Carer Availability (internal)
```http
PUT /api/carers/{carerId}/availability/block
{ "bookingId": "uuid", "startTime": "2027-05-01T08:00:00Z", "endTime": "2027-05-01T16:00:00Z" }

PUT /api/carers/{carerId}/availability/unblock
{ "bookingId": "uuid" }
```

**Response**: `204 No Content`. Called by the orchestrator; direct end-user calls are refused (see Dual-JWT below). Carer-declared availability (`PF-23`) is not implemented.

### Delete Carer (Erasure — `ORG_ADMIN` Only)
```http
DELETE /api/carers/{carerId}
```

**Response**: `204 No Content` (Restricted to `ORG_ADMIN` within the carer's organisation. Fails with `409 Conflict` if the carer holds any active or upcoming availability blocks with `endTime > now`; cancelling through `POST /api/booking-orchestration/cancel-booking` releases the block; a shift cancelled directly on `booking-service` keeps its block until the same booking is sent to `cancel-booking`. Under a `PESSIMISTIC_WRITE` row lock, deletes the carer record and historical availability blocks and awaits broker confirmation of the v1 `CarerDeleted` event — rolling back the DB delete with `503 Service Unavailable` if publishing fails so retries remain safe. `view-maintenance-service` records a `DeletedCarer:{carerId}` tombstone before purging `CarerData:{carerId}`, `AvailableShiftsPerCarer:{carerId}`, and all `EligibleCarersPerShift:*` entries so concurrent booking writes cannot resurrect the carer.)

### Get Carer Details
```http
GET /api/carers/{carerId}
```

**Response**: `200 OK` (Returns carer object)

### Get All Carers (Paginated)
```http
GET /api/carers?page=0&size=20
```

**Response**: `200 OK` (Returns a paginated `PageResponse<CarerResponse>` envelope; `page >= 0`, `1 <= size <= 100`, sorted by `createdAt DESC, id ASC`)
```json
{
  "content": [
    {
      "id": "uuid",
      "firstName": "John",
      "lastName": "Smith",
      "grade": "RN"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### Get Carer Availability Blocks
```http
GET /api/carers/{carerId}/availability/blocks
```

**Response**: `200 OK`
```json
[
  {
    "id": "uuid",
    "carerId": "uuid",
    "bookingId": "uuid",
    "startTime": "2027-05-01T08:00:00Z",
    "endTime": "2027-05-01T16:00:00Z",
    "blockedBy": "string",
    "createdAt": "iso-datetime"
  }
]
```

---

## ✉️ Invitations & Orchestrated Cancellation (Phase 2)

### Cancel a Booking and Release Availability
```http
POST /api/booking-orchestration/cancel-booking
Content-Type: application/json

{ "bookingId": "uuid", "cancellationReason": "Ward closed" }
```

`ORG_ADMIN` or `FACILITY_MANAGER` only. **Response**: `200 OK` with `releasedCarerId` when a block was released. If the response is `500` with `outcome=UNKNOWN`, send the same request again: an already cancelled booking goes straight to releasing its block.

It uses `PUT /api/carers/availability/release` (`{ "bookingId" }`, `internal:reconcile` only) on `carer-service`, which releases every block held for that booking.

Cancelling directly with `POST /api/bookings/{bookingId}/cancel` does not release the block; sending the same booking to `cancel-booking` afterwards does. For a `CARER` assignment carried by an invitation token, the orchestrator reads the booking with its `internal:reconcile` credential and checks organisation and self-assignment itself, so a taken or cancelled shift is a `409`, not a `403`.

### Invitations
```http
POST /api/invitations
GET  /api/invitations/{invitationId}
GET  /api/invitations/carer/{carerId}?status=&page=0&size=20
GET  /api/invitations/shift/{bookingId}?status=&page=0&size=20
POST /api/invitations/{invitationId}/respond
POST /api/invitations/{invitationId}/withdraw
```

`POST /api/invitations` takes `{ "bookingId", "carerId", "message?", "expiresAt?", "declineWaiting?" }`, is restricted to `ORG_ADMIN`/`FACILITY_MANAGER`, accepts an `Idempotency-Key`, and returns `201`. Before exposing the invitation or emitting `InvitationCreated`, `invitation-service` inserts a hidden `PREPARING` row (counted toward spam caps, excluded from reads/actions), acquires the shift's invitation lock on `booking-service` (`PUT /api/invitation-locks/{id}` with Dual-JWT `internal:invitation-lock` and the checked `termsVersion`), and promotes `PREPARING → PENDING`. If carers are waiting on the shift (`OPEN` or `HELD`), `declineWaiting: false` (default) returns `409 CARERS_WAITING` and cleans up the `PREPARING` row and idempotency record; `declineWaiting: true` declines waiting requests in `booking-service` in the same step. Reading is open to `ORG_ADMIN`, the shift facility's `FACILITY_MANAGER`, and (except the per-shift list) the invited `CARER`, who does not see `invitedBy`.

- **Respond (`POST /api/invitations/{invitationId}/respond`, `CARER` self only, optional `Idempotency-Key`):** takes `{ "decision": "ACCEPT" | "DECLINE", "reason?" }` and returns `200`. On `ACCEPT`, `invitation-service` first verifies live shift terms (`startTime`, `endTime`, `location`, and `hourlyRate >= offeredHourlyRate`) from `booking-service` (withdrawing the invitation and returning `409 INVITATION_NOT_PENDING` if terms worsened or changed before Kafka caught up), reconciles directly to `ACCEPTED` if the shift is already `BOOKED` for this carer, otherwise delegates assignment to `booking-orchestration-service` using Dual-JWT (`Authorization` carer JWT + `X-Service-Authorization` M2M JWT with `internal:invitation-assign`), commits `ACCEPTED` in its own transaction before superseding competing `PENDING` invitations per row, and surfaces `500` (`outcome=UNKNOWN`) if orchestration or local commit is uncertain. On `DECLINE`, transitions to `DECLINED`, stores optional `reason` for facility visibility, and emits a PII-free `InvitationDeclined` event.
- **Withdraw (`POST /api/invitations/{invitationId}/withdraw`, `ORG_ADMIN`/`FACILITY_MANAGER`, optional `Idempotency-Key`):** takes an optional body `{ "reason?" }`, transitions `PENDING → WITHDRAWN`, and emits `InvitationWithdrawn` (`FACILITY_WITHDRAWN`).
- **Scheduled expiry, lock maintenance & booking-event lifecycle:** a scheduled expiry job (`sanitas.invitations.expiry-poll-interval-ms`, default 60s) expires overdue `PENDING` invitations (`EXPIRED` + `InvitationExpired`). Every invitation ending (`ACCEPTED`, `DECLINED`, `WITHDRAWN`, `EXPIRED`, `SUPERSEDED`) marks its lock for release and calls `POST /api/invitation-locks/{id}/release` (`internal:invitation-lock`, M2M-only) after commit. A lock maintenance job (`sanitas.invitations.lock-maintenance-poll-interval-ms`, default 30s) aborts `PREPARING` rows stuck past `preparing-timeout-seconds` (default 60s) before releasing their locks, retries failed lock releases, and backfills locks for pre-existing `PENDING` invitations. Consuming `booking-events` supersedes competing `PENDING` invitations on `BookingBooked`, withdraws them on `BookingCancelled` (`BOOKING_CANCELLED`), and withdraws them on `BookingModified` (`SHIFT_TERMS_MODIFIED`) whenever material terms change (`startTime`, `endTime`, `location`, coordinates, `grade`, `requiredQualifications`, `shift`, or an `hourlyRate` lower than `offeredHourlyRate`); non-material notes or higher rates leave them `PENDING`.
- **Expiry:** defaults to 24 hours, capped at shift start. A supplied `expiresAt` must be at least 15 minutes ahead and no later than shift start or 7 days (`400` otherwise).
- **Eligibility:** hard eligibility and booked overlaps are enforced; soft preferences are allowed and recorded in `softExclusionReasons`.
- **`409` reason codes:** `SHIFT_NOT_OPEN`, `SHIFT_ALREADY_STARTED` (under 15 minutes to start), `CARER_NOT_ELIGIBLE`, `CARER_UNAVAILABLE_OVERLAP`, `DUPLICATE_PENDING_INVITATION` (one pending per carer and shift), `SHIFT_INVITATION_LIMIT_REACHED` (20 pending per shift by default), `CARERS_WAITING`, `SHIFT_TERMS_CHANGED`, `TRY_AGAIN_SHORTLY`, `INVITATION_EXPIRED`, `INVITATION_NOT_PENDING`.

Responses include `offeredHourlyRate`, `shiftStartTime`, `shiftEndTime` and `shiftLocation` as they were when the invitation was sent.

---

## 📊 Read API (Query Operations)

> **Pagination & Missing vs. Empty Projections (`RM-23` / `#36`):**
> - All list endpoints return a bounded `PageResponse<T>` (`page >= 0`, `1 <= size <= 100`, default `page=0, size=20`) in deterministic order.
> - Missing carer or shift projections (`CarerData:{id}` / `BookingData:{id}` absent in Redis) return RFC 9457 **`404 Not Found`**, distinct from **`200 OK`** with `content: []` / `totalElements: 0` when the entity exists in Redis with zero eligible matches (and **`503 Service Unavailable`** when orphaned entries exist without ownership metadata).
> - Distances are evaluated in **statute miles** (`distanceMiles`) via bird's-flight WGS84 Haversine (`RM-26` / `#54`).

### Get Eligible Carers for Shift
```http
GET /api/read/shift/{shiftId}/eligible-carers
GET /api/read/shift/{shiftId}/eligible-carers?maxDistance=30&sortByDistance=true&page=0&size=20
```

**Response**: `200 OK` (PII-minimised — excludes `email`, `phone`, and raw `visaStatus`; authorised callers needing contact details query `GET /api/carers/{carerId}` directly.)
```json
{
  "content": [
    {
      "carerId": "uuid",
      "organisationId": "uuid",
      "firstName": "Alex",
      "lastName": "ControlRN",
      "location": "London Central",
      "grade": "RN",
      "qualifications": ["BLS", "ACLS"],
      "maxTravelDistance": 50,
      "distanceMiles": 15.08,
      "available": true
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### Get Eligible Carers by Grade
```http
GET /api/read/shift/{shiftId}/eligible-carers/grade/{grade}?page=0&size=20
```

### Get Eligible Shifts for Carer
```http
GET /api/read/carer/{carerId}/eligible-shifts
GET /api/read/carer/{carerId}/eligible-shifts?maxDistance=30&sortByDistance=true&page=0&size=20
```

**Response**: `200 OK`
```json
{
  "content": [
    {
      "bookingId": "uuid",
      "organisationId": "uuid",
      "facilityId": "uuid",
      "facilityName": null,
      "shift": "DAY",
      "startTime": "2027-05-01T08:00:00Z",
      "endTime": "2027-05-01T16:00:00Z",
      "grade": "RN",
      "hourlyRate": 35.00,
      "location": "Watford",
      "specialRequirements": "Control Watford RN open shift",
      "requiredQualifications": ["BLS"],
      "status": "OPEN",
      "distanceMiles": 15.08
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### Get Eligible Shifts by Location
```http
GET /api/read/carer/{carerId}/eligible-shifts/location/{location}?page=0&size=20
```

### Check Carer Eligibility for Shift
```http
GET /api/read/carer/{carerId}/shift/{shiftId}/eligible
```

**Response**: `200 OK` (returns `404 Not Found` if either the carer or shift projection does not exist)
```json
{
  "carerId": "uuid",
  "shiftId": "uuid",
  "eligible": true
}
```

### Get Counts
```http
GET /api/read/carer/{carerId}/eligible-shifts/count
GET /api/read/shift/{shiftId}/eligible-carers/count
```

**Response**: `200 OK` (returns `404 Not Found` if the carer or shift projection does not exist)
```json
{
  "count": 15
}
```

### Health Check
```http
GET /api/read/health
```

Executes a real Redis `PING` probe (`RM-23` / `#36`). Returns **`200 OK`** when Redis responds `PONG`, or **`503 Service Unavailable`** when Redis is unreachable.
```json
{
  "status": "UP",
  "redis": "UP",
  "timestamp": 1798488000000
}
```

---

## 📋 Data Models

### Booking Object
```json
{
  "id": "uuid",
  "organisationId": "uuid",
  "facilityId": "uuid",
  "shift": "string",
  "startTime": "iso-utc-instant (e.g. 2027-05-01T08:00:00Z)",
  "endTime": "iso-utc-instant (e.g. 2027-05-01T16:00:00Z)",
  "grade": "string",
  "hourlyRate": "decimal",
  "location": "string",
  "latitude": "double|null (optional WGS84, paired with longitude)",
  "longitude": "double|null (optional WGS84, paired with latitude)",
  "specialRequirements": "string|null",
  "requiredQualifications": ["string"],
  "assignedCarerId": "uuid|null",
  "status": "OPEN|HELD|BOOKED|CANCELLED|COMPLETED",
  "createdAt": "iso-datetime",
  "updatedAt": "iso-datetime|null",
  "timesheetStatus": "NONE|SUBMITTED|CONFIRMED",
  "actualStartTime": "iso-utc-instant|null",
  "actualEndTime": "iso-utc-instant|null",
  "breakMinutes": "integer|null",
  "workedHours": "decimal|null (scale 2, server-computed)",
  "timesheetNotes": "string|null",
  "timesheetAdjustmentReason": "string|null",
  "timesheetSubmittedBy": "string|null (omitted for CARER unless self)",
  "timesheetSubmittedAt": "iso-utc-instant|null",
  "timesheetConfirmedBy": "string|null (omitted for CARER unless self)",
  "timesheetConfirmedAt": "iso-utc-instant|null",
  "termsVersion": "integer (goes up when the terms change)"
}
```

### Carer Object
```json
{
  "id": "uuid",
  "firstName": "string",
  "lastName": "string",
  "email": "string",
  "phone": "string",
  "location": "string",
  "grade": "string",
  "qualifications": ["string"],
  "visaStatus": "CITIZEN|SETTLED|VISA_REQUIRED",
  "maxTravelDistance": "integer (miles, optional; <= PLATFORM_CATCHMENT_RADIUS_MILES)",
  "latitude": "double (optional WGS84, paired with longitude)",
  "longitude": "double (optional WGS84, paired with latitude)",
  "status": "ACTIVE|INACTIVE|SUSPENDED",
  "createdAt": "iso-datetime",
  "updatedAt": "iso-datetime"
}
```

### EligibleCarerDto (PII-Minimised)
```json
{
  "carerId": "uuid",
  "organisationId": "uuid",
  "firstName": "string",
  "lastName": "string",
  "location": "string",
  "grade": "string",
  "qualifications": ["string"],
  "maxTravelDistance": "integer",
  "distanceMiles": "double",
  "available": "boolean"
}
```

### EligibleShiftDto
```json
{
  "bookingId": "uuid",
  "organisationId": "uuid",
  "facilityId": "uuid",
  "facilityName": "string",
  "shift": "string",
  "startTime": "iso-utc-instant (e.g. 2027-05-01T08:00:00Z)",
  "endTime": "iso-utc-instant (e.g. 2027-05-01T16:00:00Z)",
  "grade": "string",
  "hourlyRate": "decimal",
  "location": "string",
  "specialRequirements": "string",
  "requiredQualifications": ["string"],
  "status": "string",
  "distanceMiles": "double"
}
```

---

## 🚫 Error Handling

### HTTP Status Codes
- `200 OK` - Successful GET/PUT/POST request
- `201 Created` - Successful POST request (resource created)
- `204 No Content` - Successful PUT/POST request (no response body)
- `400 Bad Request` - Invalid request data or validation error
- `401 Unauthorized` - Missing, expired, untrusted, or invalid Bearer JWT
- `403 Forbidden` - Authenticated caller lacks the required role or Dual-JWT service token
- `404 Not Found` - Resource not found
- `409 Conflict` - Business rule violation, optimistic-lock conflict, or idempotency key mismatch
- `500 Internal Server Error` - Server error or unverified failed compensation (`outcome=UNKNOWN`)
- `503 Service Unavailable` - Downstream dependency unavailable or circuit breaker open

### Error Response Format (RFC 9457 `application/problem+json`)
```json
{
  "type": "urn:sanitas:error:validation",
  "title": "Validation Failed",
  "status": 400,
  "detail": "Request validation failed",
  "instance": "/api/bookings",
  "timestamp": "2026-12-18T10:30:00Z",
  "correlationId": "corr-12345"
}
```

---

## 🔄 Event-Driven Architecture

### Key Events Published (v1 Envelope — `schemaVersion: 1`, UTC `Instant occurredAt`, `aggregateVersion`, `actorId`)
- `NewCarer` - New carer registered (PII-minimised: excludes `email`, `phone`, and raw `visaStatus`, carrying derived `workAuthorization` and 2-decimal coarse coordinates `~0.5mi` while exact coordinates remain inside `carer_db`)
- `CarerUpdated` - Typed `CarerChanges` delta (emitted only when projected non-PII fields or 2-decimal coarse coordinates change)
- `CarerDeleted` - Carer erasure event (`ORG_ADMIN` `DELETE /api/carers/{id}`; purges all Redis projections)
- `BookingCreated` - New booking created
- `BookingModified` - Typed `BookingChanges` delta (including `startTime`/`endTime` on `OPEN` bookings)
- `BookingBooked` - Carer assigned to booking
- `BookingCancelled` - Booking cancelled (includes optional `previouslyAssignedCarerId` when cancelling a `BOOKED` shift)
- `BookingPullout` - Carer pulled out of booking
- `BookingCompleted` - Booked shift marked completed (removes active read projections)
- `BookingOpenToCarersChanged` - Signals whether an `OPEN` shift is open for carers to see (`openToCarers` boolean, no carer ID or reason; sent after commit and repeated until Kafka confirms it; `actorId` is always `SYSTEM:booking-service`). When `openToCarers=false`, `view-maintenance-service` hides the shift from carers' `AvailableShiftsPerCarer` while keeping it on managers' `EligibleCarersPerShift`.
- `InvitationCreated`, `InvitationAccepted`, `InvitationDeclined`, `InvitationExpired`, `InvitationWithdrawn`, `InvitationSuperseded` - PII-free v1 invitation lifecycle events published by `invitation-service` to `invitation-events` (outbound contracts for future notification and projection consumers; direct publish until transactional outbox `#1`)

> **Upgrade & versioning notes (v1):**
> - Consumers reject events with `schemaVersion != 1`. When upgrading a pre-v1 local environment, reset local Kafka topics and Redis projections once before starting services.
> - `aggregateVersion` is strictly monotonically increasing per entity (`CarerDeleted` emits `version + 1`), but consumers must tolerate **gaps** in `CarerEvent.aggregateVersion` because private contact-only updates (`email`/`phone`) increment `@Version` in `carer_db` without emitting a Kafka event.

### Event Processing
- Events are processed asynchronously via Kafka
- Read projections are eventually consistent
- All event handlers are idempotent for replay scenarios

---

## 🎯 Business Rules

### Eligibility Criteria (D-17 / `RM-26` / `#54`)
- **Hard Eligibility (Compliance & Platform Catchment):**
  1. Same non-nil `organisationId`
  2. Shift status is `OPEN` and carer status is `ACTIVE`
  3. Exact clinical `grade` match
  4. Carer holds all `requiredQualifications`
  5. Derived `WorkAuthorization` is `UNRESTRICTED` or `RESTRICTED` (`NONE`/missing fails closed)
  6. Bird's-flight WGS84 Haversine distance (`distanceMiles`) is within the configurable UK-first **platform catchment radius** (`PLATFORM_CATCHMENT_RADIUS_MILES`, default **`50` miles**)
- **Hard Availability (Committed Schedule):** Half-open `[startTime, endTime)` non-overlap against the carer's existing `BOOKED` shifts (back-to-back shifts allowed)
- **Soft Preferences (carer-narrowed, overridable via Phase 2 targeted invites):**
  - If `carer.maxTravelDistance` is unset (`null`), the carer inherits the platform catchment radius (`50` miles). Carers may narrow `maxTravelDistance` below the platform limit (`EXCEEDS_CARER_TRAVEL_RADIUS` soft exclusion), never above it.
  - Different location strings without WGS84 coordinates yield `distanceMiles: null` (`DISTANCE_UNAVAILABLE` soft exclusion; no fake hash distances).

### Grade Hierarchy
- `HCA` (Healthcare Assistant)
- `RN` (Registered Nurse)
- `Senior RN`
- `Charge Nurse`

### Visa Status Types
- `CITIZEN` - Full work rights
- `SETTLED` - Permanent residence
- `VISA_REQUIRED` - Work visa needed

---

## 🔧 Integration Guidelines

### Authentication & Service-to-Service Authorization (ADR-0001 / `#11`)
All HTTP services (`booking-service`, `carer-service`, `read-api-service`, `booking-orchestration-service`, and `invitation-service`) run as stateless **OIDC JWT Resource Servers** validated via `OIDC_ISSUER_URI` and `OIDC_JWK_SET_URI` (defaulting to `${OIDC_ISSUER_URI}/oauth2/jwks`; `booking-orchestration-service` also uses `OIDC_TOKEN_URI`, defaulting to `${OIDC_ISSUER_URI}/oauth2/token`). When migrating to Keycloak or another external OIDC provider whose paths differ from `/oauth2/jwks` and `/oauth2/token` (for example Keycloak's `/protocol/openid-connect/certs` and `/protocol/openid-connect/token`), set `OIDC_ISSUER_URI`, `OIDC_JWK_SET_URI`, and `OIDC_TOKEN_URI` explicitly.

- **Caller authentication:** Pass `Authorization: Bearer <user-jwt>`. Missing, expired, tampered, or untrusted JWTs return `401 Unauthorized` (`application/problem+json`, `urn:sanitas:error:unauthorized`, with `X-Correlation-Id`). Only `/actuator/health`, `/actuator/health/**`, `/api/read/health`, and `/api/booking-orchestration/health` are unauthenticated; all other `/actuator/**` endpoints require `ORG_ADMIN`.
- **Standard flat JWT claims (ADR-0001):** `sub`, `roles` (`ORG_ADMIN`, `FACILITY_MANAGER`, `CARER`, `VERIFIER`), plus optional tenancy claims (`org_id`, `facility_ids`, `carer_id`) and M2M `scope` (`internal:orchestrate`, `internal:reconcile`, `internal:invitation-assign`, `internal:invitation-lock`).
- **Role, ownership & tenancy scoping (`#11`, `#25`):**
  - `ORG_ADMIN` requires a non-nil `org_id` claim and is strictly scoped to resources within that organisation.
  - `FACILITY_MANAGER` requires non-nil `org_id` and non-empty `facility_ids` claims across booking, carer, orchestration, and read endpoints; booking mutations/reads and shift candidate lookups are restricted to those authorised facilities within `org_id`.
  - `CARER` requires non-nil `org_id` and `carer_id` claims; carers can read/update their own contact/location/coordinate fields and narrow their `maxTravelDistance` preference within the platform catchment ceiling (`CARER_MAX_TRAVEL_DISTANCE_LIMIT` / `PLATFORM_CATCHMENT_RADIUS_MILES`, default `50` miles), while self-modifying `status`, `grade`, `qualifications`, or `visaStatus` returns `403 Forbidden`. Carers can also view their own availability blocks and eligible-shift feed, view self-assigned bookings in their org, `OPEN` ones that are open to carers, and shifts they asked for or are invited to (with audit actor IDs `createdBy`/`updatedBy`/`bookedBy`/`cancelledBy`/`completedBy` omitted from `BookingResponse`), view their own invitations, and remove only their own `carer_id` via `booking-orchestration-service`. They cannot assign themselves directly (see Orchestrated assignment).
  - Before Phase 1 booking, `booking-orchestration-service` verifies carer existence and tenancy via `GET /api/carers/{carerId}` with the caller's user JWT so cross-org or missing carers fail fast (`403`/`404`) without mutating the booking.
  - Malformed, nil (`00000000-0000-0000-0000-000000000000`), missing, or mismatched tenancy claims fail closed with `403 Forbidden` (`urn:sanitas:error:forbidden`). If Redis ownership metadata (`CarerData`/`BookingData`) is missing or expired while a projection list exists, `read-api-service` fails closed with `503 Service Unavailable` (retry after rebuild) rather than returning unscoped data or a false `403`. `EligibilityRulesEngine` and `BookingEventHandler` also enforce same-organisation matching.
- **Unspoofable audit trail & system-credential compensation (`#26`):**
  - Every booking and carer command persists and emits the authenticated principal (`jwt.sub` for user JWTs, `SYSTEM:<client_id>` for `internal:reconcile` M2M tokens) in entity audit columns (`createdBy`, `updatedBy`, `bookedBy`, `cancelledBy`, `completedBy`, `blockedBy`) and event `actorId` fields.
  - Legacy request fields (`bookedBy`, `cancelledBy`, `pulloutBy`, `blockedBy`, `unblockedBy`) are optional and ignored.
  - Orchestrator rollback/compensation paths authenticate with `reconciler-m2m` (`scope: internal:reconcile`) rather than forwarding the user JWT, so expired user tokens cannot block rollback and compensation mutations record `SYSTEM:<reconciler-client-id>`.
  - **Remaining pilot-gate boundaries (`#64`/`#12`/`#9`/`#1`):** `client_id`/`azp` allowlists, `aud` validation, Keycloak cutover, TLS, and actuator hardening live in `#64`/`#12`; durable saga state lives in `#9`; atomic transactional outbox delivery lives in `#1`.
- **Dual-JWT S2S protection (blocks direct-service bypass):** Internal coordination endpoints (`POST /api/bookings/{id}/book`, `POST /api/bookings/{id}/pullout`, `PUT /api/carers/{id}/availability/block`, `PUT /api/carers/{id}/availability/unblock`) share the same `PathPatternRequestMatcher` between the Dual-JWT filter and authorization rules (blocking encoded-path bypasses) and require **both** the forwarded caller `Authorization: Bearer <user-jwt>` **and** `X-Service-Authorization: Bearer <m2m-jwt>` signed by the trusted issuer with `scope: internal:orchestrate` and zero `roles` — or, for background reconciliation, an `Authorization: Bearer <m2m-jwt>` with `scope: internal:reconcile` and zero `roles`. Direct end-user calls or hybrid user/scope tokens return `403 Forbidden` (`urn:sanitas:error:forbidden`). `PUT /api/carers/availability/release` accepts only the `internal:reconcile` token. The shift request and invitation lock endpoints have their own rules; see [Carers Taking Shifts](#carers-taking-shifts-80). `booking-orchestration-service` acquires and caches its M2M token automatically via OAuth2 `client_credentials` (`OAuth2AuthorizedClientManager`); Phase 1 token-acquisition outages fail fast with `503 Service Unavailable` (without `outcome=UNKNOWN`, retries, or downstream circuit-breaker failures).
- **Local synthetic dev IdP (`dev-auth-server`, `127.0.0.1:8009`):** Start with `--spring.profiles.active=local` (refuses startup if `local` is inactive, if any non-local/non-test profile is active, or if `server.address` is non-loopback). Mint synthetic RS256 user tokens via `POST http://127.0.0.1:8009/dev/tokens` (never grants `internal:*` scopes) and M2M tokens via `POST http://127.0.0.1:8009/oauth2/token` (`grant_type=client_credentials`). Pilot/production deployments replace `dev-auth-server` with Keycloak or an external OIDC provider (`#64`).

### Rate Limiting
Recommended limits for production:
- Write operations: 100 requests/minute per client
- Read operations: 1000 requests/minute per client

### Caching Strategy
- Read projections stored in Redis as per-entry Hashes (`AvailableShiftsPerCarer:{carerId}`, `EligibleCarersPerShift:{bookingId}`) indexed by Redis Sets (`Index:Carers`, `Index:Bookings`), with source metadata (`CarerData:*`, `BookingData:*`) persisted without a silent 24h TTL until explicitly removed by `BookingCancelled`, `BookingCompleted`, or `CarerDeleted`. Cross-topic listener mutations are serialized per `view-maintenance-service` instance via `ProjectionMutationLock`, and `ReadProjectionService` filters out past `OPEN` shifts (`endTime <= now`).
- **Upgrade note (v1 / Hash / Miles coordinates / UTC Instant):** HTTP shift and availability endpoints (`startTime`, `endTime`, including optional legacy `AssignCarerRequest` fields if supplied) now strictly require ISO-8601 UTC/offset strings (e.g. `2027-05-01T08:00:00Z`) and reject zone-less strings or numeric epoch values with HTTP `400`. Retained Kafka/Redis entries with legacy zone-less timestamps are parsed as UTC for upgrade resilience, and for disposable local dev stacks a full reset (`./stop.sh && docker compose down -v`) is recommended so local PostgreSQL, Kafka, and Redis start cleanly together.

### Monitoring Endpoints
- Health checks: `/actuator/health` on each service
- Metrics: `/actuator/metrics` on each service
- Kafka UI: http://localhost:9080 (development)
- Redis Insight: http://localhost:9081 (development)

---

## 📈 Performance Characteristics

### Response Times (Development)
- Write operations: < 100ms
- Read operations: < 10ms
- Event processing: < 500ms
- Projection updates: < 1s (eventual consistency)

### Scalability Features
- Stateless services enable horizontal scaling
- Kafka partitioning for high throughput
- Redis clustering for read scaling
- Database read replicas supported

---

## 🛠️ SDK Examples

### Java Integration
```java
// Create booking
BookingRequest request = new BookingRequest();
request.setFacilityId(facilityId);
request.setGrade("RN");
// ... set other fields

RestTemplate restTemplate = new RestTemplate();
ResponseEntity<Booking> response = restTemplate.postForEntity(
    "http://localhost:8001/api/bookings", 
    request, 
    Booking.class
);
```

### JavaScript Integration
```javascript
// Get eligible carers
const response = await fetch(`http://localhost:8004/api/read/shift/${shiftId}/eligible-carers`);
const eligibleCarers = await response.json();
```

### cURL Examples
See individual API sections above for detailed cURL examples.

---

**Last Updated**: December 29, 2026  
**API Version**: 1.0.0 (Phase 2 in progress — see [ROADMAP.md](ROADMAP.md))

For technical support or integration assistance, please refer to the main repository documentation or contact the development team.
