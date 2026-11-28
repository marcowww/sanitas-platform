# Sanitas Platform: Product and Production-Readiness Roadmap

The complete roadmap for the core healthcare staffing platform (backend and APIs only; no UI). It combines:

- **Part A: Product roadmap.** What the platform must do, for whom, and in what order. IDs `PF-xx`.
- **Part B: Technical foundations.** The production-readiness issues found in the backend analysis. IDs `RM-xx`.
- **Part C: Decisions and open questions.** IDs `D-xx` and `Q-xx`.

**Status legend:** `TODO` · `PARTIAL` (a prototype exists, not production-grade) · `IN PROGRESS` · `DONE` · `BLOCKED` · `WONTFIX`

## Contents

1. [Vision, scope and personas](#1-vision-scope-and-personas)
2. [Roadmap at a glance](#2-roadmap-at-a-glance)
3. [Product features (PF)](#3-product-features-pf)
4. [Target design](#4-target-design)
5. [Feature-to-foundation dependencies](#5-feature-to-foundation-dependencies)
6. [Part B: Technical foundations (RM)](#part-b-technical-foundations-rm)
7. [Part C: Decisions and open questions](#part-c-decisions-and-open-questions)

---

# Part A: Product roadmap

## 1. Vision, scope and personas

**Vision.** A core platform that matches healthcare carers to facility shifts by eligibility, and lets facility managers and carers connect through shifts and invitations, with the platform enforcing who is allowed to work what.

**Scope.** Backend services and APIs only. A UI, mobile app or notification channel consumes these APIs. Assumptions (see Q-01, Q-02): agency-managed operation, UK regulatory context.

| Persona | Needs | Today | Delivered by |
|---|---|---|---|
| **Carer** | Receive the shifts they are eligible for, receive and answer invitations, see their own shifts, declare availability | Has a profile and can be assigned by an admin; a basic per-carer eligible-shifts lookup exists | Phases 2, 3, 4, 5 |
| **Facility manager** | Define bookings (groups of shifts), see eligible carers, invite a specific carer to a shift or a whole booking, track responses, confirm hours | Can create or cancel single-shift "bookings" by bare `facilityId`; per-shift eligible-carer lookup exists | Phases 1, 3, 4, 7 |
| **Agency admin** | Onboard and compliance-check carers, find unfilled shifts, intervene, report | Can assign or remove a carer by ID | Phases 5, 7 |

**Out of scope for now:** invoicing and payroll, carer self-claim, ranking and recommendations, shift swaps, recurring bookings, multi-agency marketplace (see section 3, group H).

## 2. Roadmap at a glance

| Phase | Name | Goal | Product features | Foundations (RM) | Exit criteria |
|---|---|---|---|---|---|
| 0 | Foundations | Make the core safe to build on | none | RM-01, 02, 03, 05, 07, 08, 09, 10, 11, 13, 14 (baseline authn/authz), 16, 17, 20, 24, 27, 28, 34 | Events are reliable and idempotent; projections don't expire or lose updates; assignment is concurrency-safe; the build is reproducible; callers are authenticated |
| 1 | Facility, booking and shift model | Introduce the structure everything else hangs off | PF-01 – PF-06, PF-33, PF-34 | RM-12, 18, 21, 25 (state machine) | Facilities create bookings containing shifts through a versioned API; every command records an authenticated actor |
| 2 | Carer shift feed | Carers receive the shifts they are eligible for | PF-07 – PF-10 | RM-22, 23 | A carer can page, filter and poll their eligible open shifts with a freshness marker |
| 3 | Single-shift invitations | A facility manager invites a specific eligible carer to a shift | PF-11 – PF-15, PF-18, PF-19 | RM-04, 06 | Invite, accept, decline, withdraw and expire work end to end with re-validation and first-accept-wins |
| 4 | Booking-level invitations | Invite a carer to a group of shifts with partial acceptance | PF-16, PF-17 | none new | One invitation covers several shifts; the carer responds per shift; the facility sees booking-level coverage |
| 5 | Eligibility depth | Make "eligible" legally and operationally meaningful | PF-20 – PF-25 | RM-15, 26 | Eligibility reflects in-date compliance, declared availability, rest limits and real distance |
| 6 | Notifications (outbound events) | Let a future channel tell carers and managers what happened | PF-26 | RM-30 | Invitation and shift events are published in a stable contract for a notification service |
| 7 | Execution and operations | Close the loop and let admins run the day | PF-29 – PF-32, PF-35 | RM-29, 31 | Shifts reach `COMPLETED` with confirmed hours; admins see unfilled and expiring items; core metrics exist |
| 8 | Hardening | Make it deployable and maintainable | none | RM-19, 32, 33, 35, 36, 37, 38, 39, 40, 41 | CI/CD, container images, profiles, observability, test suites and dependency hygiene in place |
| Later | Deferred | Not committed | PF-27, PF-28, PF-36 – PF-44 | none | none |

Phase 0's no-lost-updates exit criterion depends on RM-04 (or a verified equivalent), although RM-04 is tracked in phase 3. Complete that prerequisite before closing phase 0.

Tests (RM-40) are written in every phase, not only phase 8. Observability (RM-29 – RM-31) is introduced in phase 6/7 and finished in phase 8.

## 3. Product features (PF)

### A. Facility, booking and shift model

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-01 | TODO | Facility entity | Name, address and location, contact, rate card basics and blocked-carer list. Replaces the bare `facilityId` UUID. | Facility manager, admin | RM-24 |
| PF-02 | TODO | Booking (group) and Shift split | New `Booking` groups `Shift`s. Today's `Booking` becomes `Shift` (adds `bookingId`). Booking status is derived: `OPEN`, `PARTIALLY_FILLED`, `FILLED`, `CANCELLED`. | Facility manager | RM-09, RM-25 |
| PF-03 | TODO | Facility booking APIs | Create a booking with `shifts[]`, add or cancel a shift, cancel a booking, and get or list bookings by facility, status and date range. | Facility manager | PF-02, PF-33 |
| PF-04 | TODO | Richer shift attributes | Shift type enum, urgency, notes, pay rate vs charge rate, and a `quantity` option to bulk-create identical shifts to express headcount. | Facility manager | PF-02 |
| PF-05 | TODO | Controlled vocabularies | Grades, qualifications, visa statuses and shift types become managed lists instead of free strings, so a typo can't make a carer silently ineligible. | All | RM-24 |
| PF-06 | TODO | API and event versioning and migration | `/api/v1` paths; versioned event contracts; migration of `Booking*` events, Redis keys and scripts to the `Shift*` model. | All | RM-21 |

### B. Carer shift feed

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-07 | PARTIAL | Eligible-shifts feed | `GET /carers/{id}/shifts/eligible` with `from`, `to`, `maxDistanceKm`, `sort`, cursor pagination, the booking reference and `projectionAsOf`. Add the `invited` flag in phase 3 after invitation projections exist. A basic unpaginated lookup exists today. | Carer | PF-02, RM-22, RM-23; `invited` flag: PF-11, PF-18 |
| PF-08 | TODO | Feed change cursor | `GET /carers/{id}/shifts/eligible/changes?cursor=` returns shifts added or removed since the cursor, for polling. | Carer | PF-07 |
| PF-09 | TODO | My shifts | `GET /carers/{id}/shifts?status=BOOKED` lists the carer's assigned upcoming shifts. | Carer | PF-02 |
| PF-10 | PARTIAL | Eligible carers per shift | `GET /shifts/{id}/eligible-carers`, evolved from the existing read endpoint: paginated, filtered, versioned. Only eligible carers are ever shown to the facility. | Facility manager | PF-02, RM-22 |

### C. Invitations

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-11 | TODO | Invitation aggregate and service | New `invitation-service` owning `Invitation` and `InvitationItem` (one item per shift). Item states: `PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`. | Facility manager, carer | RM-01, RM-09 |
| PF-12 | TODO | Invite a carer to a shift | `POST /shifts/{id}/invitations` with `{carerId, message, expiresAt}`. Validates eligibility on the write side as well as in the candidate list. | Facility manager | PF-11, PF-10 |
| PF-13 | TODO | Carer invitation inbox | `GET /carers/{id}/invitations?status=` and `GET /carers/{id}/invitations/{invId}` with items and shift details. | Carer | PF-11, PF-18 |
| PF-14 | TODO | Respond to invitation | `POST /carers/{id}/invitations/{invId}/responses` with per-item `ACCEPT` or `DECLINE` and an optional reason. Accept re-validates and assigns immediately through the orchestrator. Per-item results; `409` reason codes: `SHIFT_NOT_OPEN`, `CARER_NOT_ELIGIBLE`, `CARER_UNAVAILABLE_OVERLAP`, `INVITATION_EXPIRED`, `INVITATION_NOT_PENDING`. | Carer | PF-11, RM-10, RM-11, RM-13 |
| PF-15 | TODO | Withdraw, expiry and superseding | Facility can withdraw an invitation (whole or specific shifts). A scheduled job expires overdue items. When one carer accepts, other pending items on that shift become `SUPERSEDED`. | Facility manager | PF-14 |
| PF-16 | TODO | Invite to a booking (group) | `POST /bookings/{id}/invitations` with `{carerId, shiftIds?, message, expiresAt}`. Omitting `shiftIds` means all shifts the carer is eligible for. Carer accepts or declines each shift separately. | Facility manager, carer | PF-12, PF-14 |
| PF-17 | TODO | Booking-level eligible carers | `GET /bookings/{id}/eligible-carers` shows each carer with how many of the booking's shifts they can cover. | Facility manager | PF-10, PF-02 |
| PF-18 | TODO | Invitation projections and status views | `PendingInvitationsPerCarer`, `InvitationsPerBooking` and per-shift views; `GET /bookings/{id}/invitations` and `GET /shifts/{id}/invitations`. | Facility manager, carer | PF-11, RM-22 |
| PF-19 | TODO | Idempotency on commands | `Idempotency-Key` header on invite, respond and withdraw. | All | RM-05 |

### D. Eligibility depth

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-20 | TODO | Compliance documents with expiry | DBS, right to work, professional registration (e.g. NMC, HCPC), mandatory training, immunisations and references, each with an expiry date. | Admin, carer | PF-05, RM-15 |
| PF-21 | TODO | Compliance evaluated at shift time | Eligibility fails if a required document expires before the shift ends, both in projections and at command time. | All | PF-20 |
| PF-22 | TODO | Facility-specific requirements | Per-facility rules, e.g. enhanced DBS or site training. | Facility manager | PF-01, PF-20 |
| PF-23 | TODO | Carer availability | Carers declare availability and unavailability (days, leave). | Carer | PF-33 |
| PF-24 | TODO | Rest and working-time limits | 11-hour rest, weekly hours limit, consecutive nights, and travel time between shifts. | All | PF-23, RM-10 |
| PF-25 | TODO | Real distance and configurable rules | Geocoding-based distance and configurable visa and facility rules, replacing the hash-based mocks. | All | PF-01, RM-26 |

### E. Notifications

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-26 | TODO | Outbound notification events | Invitation events (`InvitationCreated`, `InvitationItemAccepted`, `...Declined`, `...Expired`, `...Withdrawn`, `...Superseded`) and shift events published in a stable contract for a future notification service. | All | PF-11, RM-01, RM-21 |
| PF-27 | TODO | Notification delivery service | A consumer of PF-26 that sends SMS, email or push to carers and facility managers. Not committed. | All | PF-26 |
| PF-28 | TODO | Notification preferences and templates | Per-user channel preferences and message templates. Not committed. | All | PF-27 |

### F. Execution, operations and governance

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-29 | TODO | Shift completion and timesheet-lite | Record worked hours, facility confirms, shift moves to `COMPLETED`. | Facility manager, carer | PF-02, PF-33 |
| PF-30 | TODO | No-show and late cancellation | Reasons, notice windows and handling for no-shows and late cancellations. | Facility manager, admin | PF-29 |
| PF-31 | TODO | Operations views | Open and unfilled shifts by facility and date, expiring compliance, pending-invitation ageing. | Admin | PF-18, PF-21 |
| PF-32 | TODO | Operational metrics | Time-to-fill, fill rate, invitation acceptance rate, cancellation rate. | Admin | PF-31 |
| PF-35 | TODO | PII handling | Data minimisation in events and projections, retention policy, erasure path. | All | RM-15 |

### G. Identity and audit

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-33 | TODO | Users, roles and ownership scoping | Roles: agency admin, facility manager, carer. A carer sees only their own feed and invitations; a facility manager acts only within their facility. | All | RM-14 |
| PF-34 | TODO | Audit trail | The authenticated actor is recorded on every command and event, replacing free-text `bookedBy`, `cancelledBy` and `pulloutBy`. | All | PF-33, RM-01 |

### H. Deferred (not committed)

| ID | Status | Feature | Description |
|---|---|---|---|
| PF-36 | TODO | Carer self-claim | Carers apply for or claim an eligible shift from the feed. |
| PF-37 | TODO | Exclusive invitation holds | An invitation reserves the shift for a period. |
| PF-38 | TODO | Ranking and recommendations | Rank candidates by reliability, preference, site history, cost and fairness. |
| PF-39 | TODO | Recurring bookings and templates | Generate shifts from templates or recurrence rules. |
| PF-40 | TODO | Shift swaps | Carers swap assigned shifts. |
| PF-41 | TODO | Money | Pay and charge split, uplifts, timesheet approval, invoicing and payroll feed. |
| PF-42 | TODO | Multi-agency marketplace | Multiple agencies and tenancy. |
| PF-43 | TODO | Geofenced clock-in | Location-verified clock-in and out. |
| PF-44 | TODO | Push event stream | SSE or similar push of new eligible shifts and invitations (pull plus outbound events was chosen first). |

## 4. Target design

### 4.1 Domain model

| Concept | Notes |
|---|---|
| **Facility** | Entity (PF-01). |
| **Booking** | Group of shifts: `facilityId`, reference or title, derived status. |
| **Shift** | Today's `Booking`: time, grade, qualifications, rate, location, `assignedCarerId`, `bookingId`. Lifecycle `OPEN → BOOKED → CANCELLED/COMPLETED`. |
| **Invitation** | Facility manager invites one carer: `bookingId`, `carerId`, `invitedBy`, `message`, `expiresAt`. |
| **Invitation item** | One per shift covered. States: `PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`. Per-item states give partial acceptance. |

### 4.2 Rules

1. **Only eligible carers can be invited.** The facility chooses from the eligible-carer list, and the invite command re-checks on the write side because the read model is eventually consistent.
2. **Accept re-validates and assigns immediately.** It checks that the shift is still open, the carer is still eligible and there is no overlapping block, then books the shift and blocks availability through the orchestrator.
3. **First accept wins.** Several invitations may be pending on one shift. Once one is accepted, the others become `SUPERSEDED`. A carer's pending invitations to overlapping shifts stay pending; a later accept gets a `409`.
4. **Idempotency.** Invite, respond and withdraw accept an `Idempotency-Key`.
5. **Feeds are advisory.** Every feed response carries `projectionAsOf`; authoritative checks happen on the write side at command time.

### 4.3 API surface (`/api/v1`)

**Carer-facing**

| Endpoint | Feature |
|---|---|
| `GET /carers/{id}/shifts/eligible?from&to&maxDistanceKm&sort&cursor&limit` | PF-07 |
| `GET /carers/{id}/shifts/eligible/changes?cursor=` | PF-08 |
| `GET /carers/{id}/shifts?status=BOOKED` | PF-09 |
| `GET /carers/{id}/invitations?status=PENDING` | PF-13 |
| `GET /carers/{id}/invitations/{invId}` | PF-13 |
| `POST /carers/{id}/invitations/{invId}/responses` (body `{responses:[{shiftId, decision: ACCEPT or DECLINE, reason?}]}`) | PF-14 |

**Facility-facing**

| Endpoint | Feature |
|---|---|
| `POST /facilities/{fid}/bookings` (with `shifts[]`), `POST /bookings/{id}/shifts` | PF-03 |
| `GET /shifts/{id}/eligible-carers` | PF-10 |
| `GET /bookings/{id}/eligible-carers` | PF-17 |
| `POST /shifts/{id}/invitations` | PF-12 |
| `POST /bookings/{id}/invitations` | PF-16 |
| `GET /bookings/{id}/invitations`, `GET /shifts/{id}/invitations` | PF-18 |
| `POST /invitations/{id}/withdraw` | PF-15 |

### 4.4 Events and projections

- **New events:** `InvitationCreated`, `InvitationItemAccepted`, `InvitationItemDeclined`, `InvitationItemExpired`, `InvitationItemWithdrawn`, `InvitationItemSuperseded`.
- **Renamed events:** `BookingBooked`, `BookingPullout` and related events become `Shift*`; `BookingCreated` splits into `BookingCreated` and `ShiftCreated`. This breaks the current contract and requires versioning (PF-06, RM-21).
- **Projections:** `AvailableShiftsPerCarer` (gains an `invited` flag), `PendingInvitationsPerCarer`, `InvitationsPerBooking`, and an `EligibleCarersPerBooking` aggregate.
- **Where it lives:** an `invitation-service` owns the invitation aggregate; accept runs through the existing orchestrator (book the shift, then block availability).

## 5. Feature-to-foundation dependencies

| Product capability | Hard prerequisites in Part B | Why |
|---|---|---|
| Any new event or projection | RM-01, RM-05, RM-08, RM-20 | State and read models must not diverge or be lost |
| Typed commands and updates | RM-03, RM-17 | No `Map<String,Object>` update payloads |
| Accepting an invitation | RM-09, RM-10, RM-11, RM-13 | "First accept wins" needs real concurrency control, a durable saga and safe retries |
| Per-carer and per-facility access | RM-14 | A carer may only see their own feed |
| Reason-coded `409` responses | RM-27 | Consistent error contract |
| Booking/Shift rename | RM-21, RM-24 | Event and schema migration |
| Feeds and booking-level aggregates | RM-22, RM-23 | The Redis `KEYS` scans and whole-list blobs don't scale to feeds |
| Notifications | RM-01, RM-21 | Reliable, versioned events |
| Compliance and PII | RM-15 | Special-category and personal data handling |

---

# Part B: Technical foundations (RM)

Production-readiness issues found in the backend analysis. Each RM item is scheduled into a phase in the table in section 2.

| Group | IDs | Items |
|---|---|---|
| P0: Data integrity and correctness | RM-01 – RM-13 | 13 |
| P0: Security and compliance | RM-14 – RM-19 | 6 |
| P1: Resilience, messaging and data | RM-20 – RM-28 | 9 |
| P1: Observability and operations | RM-29 – RM-35 | 7 |
| P2: Code quality and maintainability | RM-36 – RM-41 | 6 |

Quick wins: RM-02, RM-03, RM-07.

### P0: Data integrity and correctness (blockers)

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-01 | TODO | No atomic DB write plus event publish (dual write) | `save()` and `kafkaTemplate.send()` run in one `@Transactional` method. If Kafka fails or the process crashes before commit, the DB and read model diverge permanently. The send result is not checked. Needs an outbox table or CDC. | `booking-service/.../BookingService.java`, `carer-service/.../CarerService.java` |
| RM-02 | TODO | Projection updates lost for "non-significant" changes | Handlers only call `store*Data` when `significantChange` is true, so changes to carer email, phone or name, or a booking's rate, shift or special requirements, are never persisted to the projection. | `CarerEventHandler.java`, `BookingEventHandler.java` |
| RM-03 | TODO | Updates crash on numeric fields | `updates` is a `Map<String,Object>`, and Jackson yields `Double` or `Integer` for numbers. `(BigDecimal) updates.get("hourlyRate")` throws `ClassCastException` (HTTP 500). Same casts in event handlers (`(BigDecimal)`, `(Integer)`). Also allows arbitrary types into events. Replace with typed update DTOs. | `BookingService.updateBooking`, `BookingEventHandler.updateBookingProjectionWithChanges` |
| RM-04 | TODO | Redis read-modify-write on whole-list JSON blobs, no locking | Lists such as `AvailableShiftsPerCarer:*` are read, mutated and overwritten, so concurrent events lose updates. Breaks as soon as the consumer is scaled or made concurrent. | `ViewProjectionService.java` |
| RM-05 | TODO | Handlers not idempotent or ordered | `eventId` is generated but never used for deduplication. `BookingModified` or `BookingBooked` arriving before `BookingCreated` is silently dropped and never retried. No versioning or sequence check. | event handlers |
| RM-06 | TODO | Projection rebuild re-opens booked shifts | Modified bookings and carers are re-evaluated "as new". A `BOOKED` booking can reappear in carers' lists and conflicts are not re-applied. | `updateEligibilityProjectionsForModifiedBooking`, `updateEligibilityProjectionsForModifiedCarer` |
| RM-07 | TODO | Pullout restoration is wrong | `bookingStillOpen = anyMatch(c -> true)` is a no-op that depends on whether the eligible list is non-empty. A booking with zero eligible carers is never restored. A cancelled or booked-elsewhere booking can also be restored. | `restoreCarerEligibilityAfterPullout` |
| RM-08 | TODO | 24h TTL on authoritative projection data | `CarerData:*`, `BookingData:*` and the eligibility lists expire after 24 hours with no refresh and no rebuild or replay job, so the read model silently empties. | `PROJECTION_TTL_HOURS` in `ViewProjectionService.java` |
| RM-09 | TODO | No optimistic locking on write entities | No `@Version` on `Booking` or `Carer`. Concurrent `bookCarer` calls can both pass the `OPEN` check; last write wins, so double booking is possible. | `Booking.java`, `Carer.java` |
| RM-10 | TODO | Availability overlap check races | The check-then-insert in `blockAvailability` is not protected by a DB exclusion constraint or lock. The query uses `<=` and `>=`, so back-to-back shifts count as overlapping, whereas the view side uses strict `isBefore`. | `CarerService.blockAvailability`, `CarerAvailabilityBlockRepository.java` |
| RM-11 | TODO | Saga is in-memory and best-effort | Orchestration is two HTTP calls plus a compensating call. A crash between phases leaves the booking `BOOKED` with no availability block. Compensation emits extra `BookingBooked` or `BookingPullout` events that the read model processes. The booking is "booked" before the availability check. No saga log, retry queue or reconciliation. | `BookingOrchestrationService.java` |
| RM-12 | TODO | Orchestrator trusts client-supplied times | `startTime` and `endTime` come from the request, not the booking record, so the blocked window can differ from the real shift. | `AssignCarerRequest.java` |
| RM-13 | TODO | Retries on non-idempotent calls and business errors | `@Retry` wraps every exception, so an HTTP 4xx such as "overlapping block" is retried three times. `bookCarer` and `pulloutCarer` have no idempotency key. The circuit breaker counts business 4xx as failures. | `CarerServiceClient.java`, `BookingServiceClient.java` |

---

### P0: Security and compliance

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-14 | TODO | No authentication or authorization | No Spring Security. All write endpoints, and unrestricted `GET /api/carers` and `GET /api/bookings`, are open. `bookedBy`, `cancelledBy` and `pulloutBy` are caller-supplied free text, so they are spoofable and the audit trail is meaningless. | all services |
| RM-15 | TODO | Personal data exposed and replicated | Carer email, phone and visa status are returned from JPA entities, published in Kafka events and stored in Redis (`EligibleCarerDto`) with no encryption, minimisation or retention policy (GDPR concern; visa status may be sensitive). No right-to-erasure path (no `CarerDeleted` event). | `Carer.java`, `NewCarer.java`, `EligibleCarerDto.java` |
| RM-16 | TODO | Committed credentials and exposed infrastructure | Development database passwords are hard-coded in `application.yml` and `docker-compose.yml`. Redis has no auth, Kafka is plaintext, and DB, Redis and Kafka ports are published. `kafka-ui` and `redis-commander` use `:latest` with no auth. Actuator `health` has `show-details: always`; the orchestrator exposes `metrics`, `prometheus` and `circuitbreakers` unauthenticated. | `docker-compose.yml`, `*/application.yml` |
| RM-17 | TODO | Input validation largely missing | `@Valid` is used on request classes with no constraint annotations. Only orchestration DTOs have `@NotNull`. No `@NotBlank`, `@Email`, `@Size` or `@Positive`, and no `endTime > startTime` check. Raw `Map<String,Object>` is accepted for updates. Path-variable strings are used as filters without limits. | controllers |
| RM-18 | TODO | Entities exposed as the API contract | `Booking` and `Carer` are returned directly, and responses are unpaginated (`findAll()`). | `BookingController.java`, `CarerController.java` |
| RM-19 | TODO | No rate limiting, CORS policy, TLS or request size limits | Also: `pids/*.pid` files are tracked in git despite being listed in `.gitignore`. | all services, `pids/` |

---

### P1: Resilience, messaging and data

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-20 | TODO | No Kafka consumer error handling | No `DefaultErrorHandler`, dead-letter topic, backoff or `ErrorHandlingDeserializer`. One malformed message (poison pill) makes the listener loop forever, and any exception blocks that partition. | `view-maintenance-service` |
| RM-21 | TODO | Event schema and topic handling | Events are unversioned. Topics are auto-created with 1 partition and replication factor 1 (no `NewTopic` beans). Producer lacks `acks=all`, idempotence and retries. `eventType` string duplicates the Java type. `@JsonFormat(pattern="yyyy-MM-dd'T'HH:mm:ss")` drops sub-second precision. All timestamps are zone-less `LocalDateTime` (no UTC or `Instant`). | `shared/.../events`, `docker-compose.yml` |
| RM-22 | TODO | Redis access pattern | `redisTemplate.keys("Prefix:*")` is O(N) and blocks Redis. Used for every booking or carer event (`getAllCarerIds`, `getAllBookingIds`, `removeBookingFromAllCarerProjections`, `removeCarerFromAllShiftProjections`). Each new booking scans all carers and vice versa (O(N·M) with a round-trip per item). Needs `SCAN`, index sets or `SET`/`HASH` structures. No Redis HA. | `ViewProjectionService.java` |
| RM-23 | TODO | Read API has no staleness signal | Returns an empty list for both "unknown carer" and "projection expired or missing". No projection version or lag, no pagination. `/api/read/health` duplicates actuator and always reports healthy. | `ReadProjectionService.java`, `ReadApiController.java` |
| RM-24 | TODO | No schema management | `ddl-auto: update` against the production database. `flyway-core` is declared but there are no migrations. No indexes beyond the PK and the unique email (bookings by status, carer, time; blocks by carer and time), no check constraints, no unique constraint on `carer_id` plus `booking_id`. | `booking-service`, `carer-service` |
| RM-25 | TODO | Domain state machine incomplete | `cancelBooking` doesn't check status (a `COMPLETED` or `CANCELLED` booking can be cancelled again). `pulloutCarer` doesn't check status. Nothing transitions a booking to `COMPLETED`. `bookCarer` doesn't check carer status, existence or eligibility. `updateBooking` on a `BOOKED` booking can change grade or qualifications. Start and end time updates are not supported on the write side, though the handler expects them. `CarerStatus` is never used for eligibility. | `BookingService.java`, `CarerService.java` |
| RM-26 | TODO | Eligibility rules engine is mocked | Distance is `hashCode() ^ hashCode() % 1000`. "Restricted facility" is `facilityId.hashCode() % 10 == 0`. Visa handling is hardcoded strings. The carer's availability blocks are not considered. `calculateDistance` NPEs on null locations. Distance is miles in comments and `km` in DTO fields. | `EligibilityRulesEngine.java` |
| RM-27 | TODO | Error handling | No `@ControllerAdvice`. Domain errors are bare `RuntimeException`s, so clients get 500 for not-found, conflict and validation. No problem-detail format or correlation IDs. The orchestrator catches `Exception` and returns a hand-built 500 map. | all controllers |
| RM-28 | TODO | Orchestration module wiring | `booking-orchestration-service` is in `settings.gradle.kts` but excluded from the shared Spring Boot `configure` block, duplicating plugin setup. `resilience4j-spring-boot3` needs `spring-boot-starter-aop` for `@CircuitBreaker` and `@Retry`, which wasn't found declared (verify). Fallbacks only rethrow. | `build.gradle.kts`, `booking-orchestration-service/build.gradle.kts` |

---

### P1: Observability and operations

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-29 | TODO | Metrics and Redis config wrong or absent | `management.metrics.export.prometheus.enabled` is the Boot 2 property and there is no `micrometer-registry-prometheus`, so `/actuator/prometheus` won't exist. `spring.redis.*` is the old prefix (Boot 3 uses `spring.data.redis.*`), so timeout and pool settings are likely ignored; the pool also needs `commons-pool2`. Other services expose only `health,info,metrics`. | `*/application.yml` |
| RM-30 | TODO | No tracing, structured logging or correlation ID | Application code and resilience4j log at `DEBUG`. Logs include full event payloads and PII (`log.info("Received booking event: {}", event)`) and banner-style messages. | event handlers, `application.yml` |
| RM-31 | TODO | No probes, graceful shutdown or lag monitoring | No liveness or readiness probes, health groups, graceful shutdown config, DLQ monitoring or consumer lag metrics. | all services |
| RM-32 | TODO | No Dockerfiles, CI/CD or deployment manifests | Services start via `nohup ./gradlew bootRun` in `start.sh`. Compose has no healthchecks or `depends_on` conditions. Kafka is ZooKeeper-mode `cp-kafka:7.4` with a local-only advertised-listener setup. | `start.sh`, `docker-compose.yml` |
| RM-33 | TODO | Hardcoded config | Hosts and ports are `localhost`; no profiles (`application-prod.yml`), no externalized secrets, no environment overrides (contradicts guideline #6). | `*/application.yml` |
| RM-34 | TODO | No Gradle wrapper in the repo | `gradlew`, `gradlew.bat` and `gradle/` are in `.gitignore`, yet `start.sh` calls `./gradlew`. Builds are not reproducible and a fresh clone doesn't build. | `.gitignore`, `start.sh` |
| RM-35 | TODO | Dependency hygiene | Spring Boot 3.2.0 is out of support. Jackson 2.15.2, Lettuce 6.2.4, postgresql 42.6.0 and flyway-core 9.21.1 are pinned over the BOM, as are JUnit 5.9.2 and Mockito 5.1.1. `spring-cloud-contract-wiremock:4.0.4` doesn't match Boot 3.2 (needs 4.1.x). Kafka UI and Redis Commander use `:latest`. No dependency scanning. | `build.gradle.kts`, module build files |

---

### P2: Code quality and maintainability

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-36 | TODO | Duplicated and oversized code | Copy-pasted `if (updates.containsKey(...))` chains. `BookingEventHandler` is 522 lines with a repeated read, mutate, write pattern. Redis key prefixes are duplicated as strings in `ReadProjectionService` and `ViewProjectionService`. `calculateDistance` is duplicated. Hand-written getters and setters on entities and DTOs (use Lombok or records). | multiple |
| RM-37 | TODO | Entities set `id` and `createdAt` in the no-arg constructor | Every JPA load generates a throwaway UUID and timestamp. `save()` does a `SELECT` first (merge) on insert. `CarerAvailabilityBlock` uses `@GeneratedValue` while `createdAt` is set manually. `updatedAt` is only set by `@PreUpdate` and stays null on insert. | `Booking.java`, `Carer.java`, `CarerAvailabilityBlock.java` |
| RM-38 | TODO | Transaction and injection style | Redundant `@Autowired` on constructors. `@Transactional` on the whole service class, including reads with no `readOnly = true`. `spring.jpa.open-in-view` not disabled. | services |
| RM-39 | TODO | JPA details | `@ElementCollection` qualifications use a `List` with no ordering or uniqueness. Qualification lookups use a `JOIN` with no index. `@NotNull` is declared but `@Column(nullable = false)` is not, so the DB doesn't enforce it. Money is a plain `BigDecimal` with no precision, scale or currency. | domain classes |
| RM-40 | TODO | Test coverage minimal | Three test classes (`BookingServiceTest` 2 tests, `EligibilityRulesEngineTest` 3). None for carer-service, read-api, event handlers, orchestrator or controllers, and no integration tests (Testcontainers for Kafka, Postgres, Redis). Saga failure paths are untested. No coverage tooling, linting or static analysis (Checkstyle, SpotBugs, Sonar). | `*/src/test` |
| RM-41 | TODO | Repo hygiene | Python scripts and generators in the repo root. Duplicated docs (`API_SUMMARY.md`, `API_TESTS.md`, `TEST_DATA_GENERATION.md`, `ELIGIBILITY_EXPLORER_SPEC.md`). `.vscode/` partly tracked. `cleanup-datastores.sh` runs `FLUSHALL` and `DROP SCHEMA public CASCADE` with no environment guard. | repo root, `scripts/` |

---

# Part C: Decisions and open questions

## Decisions made

| ID | Decision | Effect |
|---|---|---|
| D-01 | A **Booking** is a group that contains **Shifts**; today's `Booking` is renamed `Shift`. | PF-02, PF-06 |
| D-02 | **Accepting** an invitation assigns the carer immediately, after write-side re-validation. A carer is never shown to the facility unless they are eligible. | PF-12, PF-14 |
| D-03 | For a booking-level invitation, the carer **accepts or declines each shift separately** (partial acceptance). | PF-16 |
| D-04 | Carers receive shifts and invitations by **pull** (REST feed and inbox with change cursors). **Outbound notification events** come later (PF-26). An SSE push stream is deferred (PF-44). | PF-07, PF-08, PF-26 |
| D-05 | Eligibility reads are **advisory**; every assignment is re-validated on the write side. | section 4.2 |

## Open questions

| ID | Status | Question | Assumed for now |
|---|---|---|---|
| Q-01 | OPEN | Operating model: single agency (admin-driven), marketplace, or facility-direct internal bank? | Agency-managed |
| Q-02 | OPEN | Jurisdiction and regulation: UK assumed (HCA/RN/RGN grades, DBS, NMC, CQC, GDPR). | UK |
| Q-03 | OPEN | Money scope: does the MVP stop at recording hours, or must it produce invoices or a payroll file? | Recording hours only |
| Q-04 | OPEN | Can a shift have several pending invitations at once, or should an invite hold the shift exclusively? | Several allowed; first accept wins |
| Q-05 | OPEN | Default and maximum invitation expiry (e.g. a cap relative to shift start). | None set |
| Q-06 | OPEN | Limits on invitations per shift or per carer to prevent spam. | None set |
| Q-07 | OPEN | Is a carer's decline reason visible to the facility, and can the facility re-invite after a decline? | Visible; re-invite allowed |
| Q-08 | OPEN | Can a carer withdraw after accepting (today's pullout), and with what notice rules? | Pullout exists; rules undefined |
| Q-09 | OPEN | Carer engagement: do carers use their own login and accept flow from day one, or does an admin act on their behalf at first? | Carers use their own login |
