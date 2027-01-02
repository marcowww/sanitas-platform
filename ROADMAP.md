# Sanitas Platform: Product and Production-Readiness Roadmap

The roadmap for Sanitas, an open-source experimental healthcare staffing platform. It combines:

- **Part A: Product roadmap.** What the platform must do, for whom, and in what order. IDs `PF-xx`.
- **Part B: Technical foundations.** The production-readiness issues found in the backend analysis. IDs `RM-xx`.
- **Part C: Decisions and open questions.** IDs `D-xx` and `Q-xx`.

**Status legend:** `TODO` · `PARTIAL` (a prototype exists, not production-grade) · `IN PROGRESS` · `DONE` · `BLOCKED` · `WONTFIX`

The feature and foundation inventories describe targets and reported gaps, not
proof that they are implemented or safe for real staffing. The phase plan is
an ordering guide for a solo maintainer, not a promise of dates.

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

**Vision.** Open-source staffing software that helps care providers connect
shifts with qualified, available professionals, with the aim of widening
access to care and reducing costs. Sanitas is not a patient-facing care
marketplace. Software alone cannot guarantee either outcome.

**Scope.** Provider-led staffing, reusable APIs and usable open-source
interfaces for providers and professionals. Providers publish shifts;
professionals can receive invitations, apply or claim where the shift's
workflow allows. Eligibility information is advisory until checked against
authoritative data for an assignment.

Sanitas should support an organisation running its own instance and multiple
organisations sharing an instance. Independent instances may eventually opt in
to connect their professional directories. Shared directory listings and
verifications are not blanket permission to work: providers make decisions
against their own requirements. The core should be reusable internationally,
with UK rules addressed first. Jurisdiction-specific rules need domain and
legal review before real-world reliance.

| Persona | Needs | Today | Delivered by |
|---|---|---|---|
| **Professional / carer** | Manage their profile and directory visibility, find eligible shifts, respond to invitations, apply or claim, and see assignments | Has a profile and can be assigned by an admin; a basic per-carer eligible-shifts lookup exists | Local slice, pilot and later engagement |
| **Provider / facility manager** | Publish shifts, see suitable professionals, invite or select them, and confirm hours | Can create or cancel single-shift "bookings" by bare `facilityId`; per-shift eligible-carer lookup exists; a carer can be invited but cannot yet accept | Local slice and pilot |
| **Organisation administrator** | Manage access, professional records and verification, resolve exceptions and oversee staffing | Can assign or remove a carer by ID; organisation-scoped roles are not implemented | Pilot and shared deployment |
| **Verifier / network operator** | Record verifications and participate in a trusted, connected directory | Not implemented | Directory and connected instances |

The current code calls a single shift a `Booking`; the proposed group/shift
split is not implemented. Rates and worked hours are in scope. Patient
records, clinical decisions, invoicing, payroll and handling payments are
outside the product boundary. Ranking, shift swaps, recurring bookings and an
agency marketplace are deferred, not prerequisites for provider-led staffing.

## 2. Roadmap at a glance

| Phase | Goal and representative work | Exit criteria |
|---|---|---|
| 0: Local synthetic end-to-end slice | Prove the existing 5-service CQRS and orchestration model locally with synthetic data: green reproducible Gradle build, verified local network isolation, create a synthetic carer and shift, observe eligible and ineligible projections, and assign through the orchestrator. No invitations or new domain aggregates yet. | `./gradlew build` is green, and a repeatable synthetic scenario exercises the existing services end to end, including an ineligible or failed path. Errors and unknown outcomes are visible; known concurrency and recovery limits are documented. No real staffing use. |
| 1: Pilot readiness and safety gate | Make the chosen workflow safe enough for a controlled real-user pilot: authentication, scoped authorization, privacy, validation, audit, secure deployment, assignment correctness and recovery (PF-33 – PF-35; RM-01 – RM-21, RM-23 – RM-28, RM-30, RM-33). Replace mock eligibility decisions needed by the pilot and record service-boundary decisions (ADR) before Phase 2. | The gate below is met and evidenced for the exposed workflow before real data or external access. Remaining work outside the pilot is explicitly disabled or documented. |
| 2: Usable provider and professional flow | Deliver a small usable interface (PF-45) and the pilot's single-shift invitations (PF-11 – PF-15, PF-19) and worked hours (PF-29) on today's single-shift `Booking` model (using its existing `hourlyRate` and basic lookup). | An authorised provider and professional can complete the agreed single-shift pilot workflow, see its status and resolve errors; tested eligibility and operational policies are appropriate to that pilot. |
| 3: Facilities, grouped bookings and shift feeds | Introduce the Facility entity (PF-01), grouped Booking/Shift split and richer shift attributes (PF-02 – PF-04), controlled vocabularies (PF-05), API/event versioning and migration (PF-06), scalable Redis access patterns (RM-22), and extended advisory feeds and assigned shift views (PF-07 – PF-10). | Facilities, grouped bookings and scalable paginated feeds operate end to end with versioned contracts and tested migrations; advisory reads never act as write authority. |
| 4: Applications, direct claims and booking-level invitations | Add shift applications (PF-46), permitted direct claims (PF-36), booking-level invitations with per-shift partial acceptance (PF-16 – PF-17) and invitation projections/status views (PF-18). | Applications require a provider decision; claims and invitation accepts assign only after authoritative checks. Concurrent attempts cannot produce conflicting assignments. |
| 5: Organisation boundaries and UK eligibility depth | Support independently operated and shared instances with organisation isolation (PF-47); deepen jurisdiction-aware eligibility starting with reviewed UK requirements, compliance evidence, facility rules, availability, rest limits and real distance (PF-20 – PF-25, PF-51). | Access is tested across organisations, including direct service paths and projections; rules state their jurisdiction, authority and limitations. |
| 6: Shared directory and verification | Add jointly controlled professional listings (PF-48), shared verification records and hybrid trust governance (PF-49, PF-52). | Sharing choices, provenance, expiry, withdrawal and trust decisions are defined and tested within an instance; providers can assess evidence against their own requirements. |
| 7: Connected instances | Connect independent instances by opt-in (PF-50), after identity, trust, privacy and operational responsibilities are agreed. | Cross-instance access, update and withdrawal behaviour, failures and recovery are tested; a standalone instance remains usable without the network. |
| 8: Notifications and operational insights | Publish stable outbound notification events for a future consumer (PF-26); add no-show and late cancellation handling (PF-30), operational views and metrics (PF-31 – PF-32), and production metrics, probes, graceful shutdown and lag/DLQ monitoring (RM-29, RM-31). | Outbound notification contracts, operational visibility and service health/lag monitoring are tested and documented. |
| 9: Deployment, testing and codebase hardening | Deliver Dockerfiles, CI/CD and deployment manifests (RM-32), dependency hygiene (RM-35), codebase and JPA maintainability improvements (RM-36 – RM-39), expanded test coverage and quality gates (RM-40), repository hygiene (RM-41), and a microservice onboarding/extraction blueprint. | Reproducible containerised builds, automated quality gates, maintainable service conventions and a documented service-addition blueprint are in place. |

**First slice, in small steps:**

1. Make a fresh local build green and reproducible and verify local network
   isolation (RM-34, RM-16, including fixing the baseline test compile error).
   Use isolated synthetic data and do not reset shared infrastructure.
2. Create synthetic professionals (eligible and ineligible) and a shift through
   the existing write services; observe the eligible-shift and eligible-carer
   reads. Show missing, pending or failed results where detectable; do not
   claim freshness unless it can be verified.
3. Assign the eligible professional through `booking-orchestration-service`
   using the current single-shift `Booking` model; observe the write-side
   outcome and resulting projection updates. Show errors or an unknown outcome
   rather than reporting a success that cannot be confirmed.
4. Provide a repeatable end-to-end check for one successful path and at least
   one ineligible or failed path. Document the mock rules, concurrency and
   recovery limitations. Defer invitations, the full feed, grouped bookings and
   cross-instance features.

**Local-only boundary.** Phase 0 uses synthetic records only. Bind all
services, datastores and development tools to localhost or an equivalently
isolated test environment, verify that isolation, and do not expose the
prototype or treat its mock rules as real eligibility. Authentication and
service-to-service security can be deferred only inside that boundary.

**Before a real-user pilot or externally reachable deployment.** Require
authenticated users, authorisation at owning services with organisation and
professional scoping, and no direct-service bypass. Protect infrastructure and
secrets; use authenticated, encrypted service-to-service connections across
machines or less-trusted networks. Minimise personal data and logs, define
retention and erasure, validate inputs, record actors, and provide operational
recovery. Assignment must revalidate current facts, prevent conflicting
assignments and overlapping availability, handle unknown outcomes and safe
retries, and reconcile incomplete cross-service operations. Events and
projections needed by the workflow must be durable, replayable or
rebuildable, idempotent and protected from lost updates; RM-04 is a
prerequisite here, not a later invitation enhancement. Validate these
properties with failure, concurrency and access-control tests. External
access with synthetic data still requires protection against abuse and direct
service exposure.

Tests are written in every phase (RM-40). Implement only what the selected
slice needs locally, but do not use that shortcut to weaken the pilot gate.
The [Eligibility Explorer](ELIGIBILITY_EXPLORER_SPEC.md) is a separate demo
specification, not a production interface or proof of pilot readiness.

## 3. Product features (PF)

### A. Facility, booking and shift model

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-01 | TODO | Facility entity | Name, address and location, contact, rate card basics and blocked-carer list. Replaces the bare `facilityId` UUID. | Facility manager, admin | RM-24 |
| PF-02 | TODO | Booking (group) and Shift split | New `Booking` groups `Shift`s. Today's `Booking` becomes `Shift` (adds `bookingId`). Booking status is derived: `OPEN`, `PARTIALLY_FILLED`, `FILLED`, `CANCELLED`. | Facility manager | RM-09, RM-25 |
| PF-03 | TODO | Facility booking APIs | Create a booking with `shifts[]`, add or cancel a shift, cancel a booking, and get or list bookings by facility, status and date range. | Facility manager | PF-02, PF-33 |
| PF-04 | TODO | Richer shift attributes | Shift type enum, urgency, notes, published rate, and a `quantity` option to bulk-create identical shifts to express headcount. | Facility manager | PF-02 |
| PF-05 | TODO | Controlled vocabularies | Grades, qualifications, visa statuses and shift types become managed lists instead of free strings, so a typo can't make a carer silently ineligible. | All | RM-24 |
| PF-06 | TODO | API and event versioning and migration | `/api/v1` paths; versioned event contracts; migration of `Booking*` events, Redis keys and scripts to the `Shift*` model. | All | RM-21 |

### B. Carer shift feed

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-07 | PARTIAL | Eligible-shifts feed | `GET /carers/{id}/shifts/eligible` with `from`, `to`, `maxDistanceKm`, `sort`, cursor pagination, the booking reference and `projectionAsOf`. Add the `invited` flag after invitation projections exist. A basic unpaginated lookup exists today; the local slice may use that lookup before the full feed. | Carer | Full feed: PF-02, RM-22, RM-23; `invited` flag: PF-11, PF-18 |
| PF-08 | TODO | Feed change cursor | `GET /carers/{id}/shifts/eligible/changes?cursor=` returns shifts added or removed since the cursor, for polling. | Carer | PF-07 |
| PF-09 | TODO | My shifts | `GET /carers/{id}/shifts?status=BOOKED` lists the carer's assigned upcoming shifts. | Carer | PF-02 |
| PF-10 | PARTIAL | Eligible carers per shift | `GET /shifts/{id}/eligible-carers`, evolved from the existing read endpoint: paginated, filtered, versioned. The advisory list aims to show eligible carers but can be stale; commands must revalidate. The local slice can use the basic existing lookup. | Facility manager | Full list: PF-02, RM-22, RM-23 |

### C. Invitations (advanced targeted outreach)

Invitations are a future workflow built on top of core shift matching,
availability and notifications: when a care home books a shift and a preferred
carer does not appear in the default matching list (for example, because they
marked themselves unavailable that day or fall outside a soft preference), the
care home can invite that specific carer directly instead of going to another
agency or calling for a manual phone override. The carer receives a notification
(typically on their phone), reviews the shift, and decides whether to accept.

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-11 | DONE | Invitations | Dedicated `invitation-service` (`invitation_db`, Phase 2; decided in [ADR-0001](docs/adr/0001-service-boundaries-and-auth.md)) owning single-shift `Invitation` in Phase 2 (`#37`–`#41`, `#43`; evolving to grouped `Invitation` + per-shift `InvitationItem` in Phase 4 `PF-16`). Full state machine delivered: `PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`, with v1 PII-free Kafka events (`#1` transactional outbox remains in the Pre-Pilot Gate). | Facility manager, carer | RM-01, RM-09, ADR #78 (done) |
| PF-12 | DONE | Invite a carer to a shift | Implemented as `POST /api/invitations` with `{bookingId, carerId, message?, expiresAt?}` (`#38`). Validates D-17 hard compliance, shift state, expiry bounds (`Q-05`), and spam caps (`Q-06`) on the write side while supporting targeted invitations for preferred carers (`PF-53`, `Q-16`). | Facility manager | PF-11; candidate lookup: PF-10 |
| PF-13 | DONE | Carer invitation inbox | Implemented as `GET /api/invitations/carer/{carerId}?status=` and `GET /api/invitations/{id}` (`#39`), returning shift time, location, and offered hourly rate snapshots with `invitedBy` hidden from carers. Projected read-side inbox (`PF-18`) lands in Phase 4. | Carer | PF-11; full projected inbox: PF-18 |
| PF-14 | DONE | Respond to invitation | Single-shift endpoint delivered in `#40` (`POST /api/invitations/{id}/respond` with `ACCEPT` or `DECLINE` and optional `reason`). `ACCEPT` delegates assignment via Dual-JWT (`internal:invitation-assign`) to `booking-orchestration-service`, supersedes competing `PENDING` invitations, surfaces `500 outcome=UNKNOWN` on uncertain outcomes, and returns reason-coded `409` responses (`SHIFT_NOT_OPEN`, `CARER_NOT_ELIGIBLE`, `CARER_UNAVAILABLE_OVERLAP`, `INVITATION_EXPIRED`, `INVITATION_NOT_PENDING`). Per-item grouped responses land in Phase 4 (`PF-16`). | Carer | PF-11; RM-09 – RM-13 |
| PF-15 | DONE | Withdraw, expiry and superseding | Single-shift lifecycle delivered in `#41`: facility/admin withdrawal (`POST /api/invitations/{id}/withdraw`), scheduled expiry job transitioning overdue `PENDING` rows to `EXPIRED`, immediate superseding on `ACCEPT`, and Kafka `booking-events` consumer reacting to `BookingBooked` (`SUPERSEDED`), `BookingCancelled` (`WITHDRAWN`), and material `BookingModified` or lower `hourlyRate` (`WITHDRAWN`). Grouped per-shift withdrawal lands in Phase 4 (`PF-16`). | Facility manager | PF-14 |
| PF-16 | TODO | Invite to a booking (group) | `POST /bookings/{id}/invitations` with `{carerId, shiftIds?, message, expiresAt}`. Omitting `shiftIds` means all shifts the carer is eligible for. Carer accepts or declines each shift separately. | Facility manager, carer | PF-12, PF-14 |
| PF-17 | TODO | Booking-level eligible carers | `GET /bookings/{id}/eligible-carers` shows each carer with how many of the booking's shifts they can cover. | Facility manager | PF-10, PF-02 |
| PF-18 | TODO | Invitation projections and status views | `PendingInvitationsPerCarer`, `InvitationsPerBooking` and per-shift views; `GET /bookings/{id}/invitations` and `GET /shifts/{id}/invitations`. | Facility manager, carer | PF-11, RM-22 |
| PF-19 | DONE | Idempotency on commands | Durable `Idempotency-Key` records (`invitation_idempotency_records`, `Persistable<String>` insert-only) delivered on invite create, respond (`ACCEPT`/`DECLINE`), and withdraw (`#43`). Applications and direct claims will reuse the same pattern in Phase 4 (`PF-36`, `PF-46`). | All | RM-13; event processing also needs RM-05 |
| PF-53 | PARTIAL | Targeted invite for unavailable or non-matching preferred carers | Allow a care home to invite a specific preferred carer who is absent from the default matching list (e.g. marked unavailable that day or outside soft preferences), replacing manual agency overrides while enforcing hard legal/clinical compliance and non-overlapping booked shifts (Q-16). Single-shift targeted inviting with recorded soft exclusions and carer `ACCEPT`/`DECLINE` work (`#38`, `#40`); declared soft unavailability (`PF-23`) lands in Phase 5. | Facility manager, carer | PF-11, PF-12, PF-23, Q-16 |
| PF-54 | TODO | Preferred carer lookup with exclusion reasons and review context | Let care homes find familiar/preferred carers outside the default available list with clear soft-exclusion reasons (e.g. declared unavailable, distance preference), and display full shift and override context when the carer reviews the invitation. | Facility manager, carer | PF-10, PF-13, PF-23, PF-53 |
| PF-55 | TODO | Mobile/push invitation alerts for carers | Deliver timely push/SMS/email alerts to an invited carer's phone (consuming PF-26 events) so carers who are off-app or marked unavailable can review and accept shifts without manual phone chasing. | Carer | PF-11, PF-26, PF-27 |

### D. Eligibility depth

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-20 | TODO | Compliance evidence | Record relevant evidence such as right to work, professional registration and training, with expiry where applicable. Which evidence and checks are required needs jurisdiction-specific review. | Admin, carer | PF-05, RM-15 |
| PF-21 | TODO | Compliance evaluated at shift time | Eligibility fails if a required document expires before the shift ends, both in projections and at command time. | All | PF-20 |
| PF-22 | TODO | Facility-specific requirements | Per-facility rules, e.g. enhanced DBS or site training. | Facility manager | PF-01, PF-20 |
| PF-23 | TODO | Carer availability | Carers declare availability and unavailability (days, leave). | Carer | PF-33 |
| PF-24 | TODO | Rest and working-time limits | Review jurisdiction-appropriate rest, weekly hours, consecutive nights and travel time between shifts; document exceptions and the authority for each rule. | All | PF-23, PF-51, RM-10 |
| PF-25 | TODO | Real distance and configurable rules | Geocoding-based distance and configurable visa and facility rules, replacing the hash-based mocks. | All | PF-01, RM-26 |

### E. Notifications

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-26 | TODO | Outbound notification events | Phase 2 single-shift invitation events (`InvitationCreated`, `InvitationAccepted`, `InvitationDeclined`, `InvitationExpired`, `InvitationWithdrawn`, `InvitationSuperseded`; evolving to per-item `InvitationItem*` events in Phase 4 `PF-16`) and shift events published in a stable, PII-minimised contract for a future notification service. | All | PF-11, RM-01, RM-21 |
| PF-27 | TODO | Notification delivery service | A consumer of PF-26 that sends SMS, email or push to carers and facility managers. Not committed. | All | PF-26 |
| PF-28 | TODO | Notification preferences and templates | Per-user channel preferences and message templates. Not committed. | All | PF-27 |

### F. Execution, operations and governance

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-29 | PARTIAL | Shift completion and timesheet-lite | Single-shift backend delivered in `#57`: carer or manager submits worked hours, facility confirms on completion (with an adjustment reason for changes), shift moves to `COMPLETED`, and recorded hours block pullout and cancel; the web UI (`#76`) covers both sides. Remaining: a way to reject or withdraw a submission, history of adjusted values, and grouped bookings (`PF-02`). | Facility manager, carer | PF-33, RM-21 (#29 done); grouped bookings: PF-02 |
| PF-30 | TODO | No-show and late cancellation | Reasons, notice windows and handling for no-shows and late cancellations. | Facility manager, admin | PF-29 |
| PF-31 | TODO | Operations views | Open and unfilled shifts by facility and date, expiring compliance, pending-invitation ageing. | Admin | PF-18, PF-21 |
| PF-32 | TODO | Operational metrics | Time-to-fill, fill rate, invitation acceptance rate, cancellation rate. | Admin | PF-31 |
| PF-35 | PARTIAL | PII handling | Minimised personal data in Kafka events and Redis projections (`email`, `phone`, and raw `visaStatus` stripped from `NewCarer`, `CarerUpdated`, `CarerData:*`, and `EligibleCarerDto`; matching uses derived `WorkAuthorization` enum only; contact-only edits stay inside `carer_db` without Kafka emission) and added `ORG_ADMIN`-only erasure (`DELETE /api/carers/{id}` deleting carer + availability blocks and emitting `CarerDeleted` to purge all Redis projections) (#61, #53). Formal legal retention policies, automated audit/outbox pruning, and DB encryption-at-rest hardening remain for the Pre-Pilot Gate. | All | RM-15 |

### G. Identity and audit

| ID | Status | Feature | Description | Persona | Depends on |
|---|---|---|---|---|---|
| PF-33 | DONE | Users, roles and ownership scoping | Enforced ADR-0001 `org_id`, `facility_ids`, and `carer_id` resource ownership scoping via fail-closed `SanitasPrincipal` across `booking-service` (`V5` `organisation_id`, omitting audit actor IDs from `CARER` responses), `carer-service` (`V6` `organisation_id`, blocking carer self-edits to `status`/`grade`/`qualifications`/`visaStatus` while allowing `maxTravelDistance` narrowing within the configurable UK-first platform catchment `PLATFORM_CATCHMENT_RADIUS_MILES` / `CARER_MAX_TRAVEL_DISTANCE_LIMIT`, default `50` miles, and requiring non-empty `facility_ids` for `FACILITY_MANAGER`), `read-api-service` (org/facility/carer-scoped Redis projections with `503` on expired/missing ownership metadata), `view-maintenance-service` (org-isolated eligibility matching and cross-org `BookingBooked` guard + metadata TTL renewal), and `booking-orchestration-service` (fail-fast carer/tenancy checks, preflight `GET /api/carers/{id}` check before booking, and downstream `403` propagation) (#25, #54). Per-organisation travel-distance caps belong with `organisation-service` (Phase 3); shared directory visibility remains in PF-48; Keycloak cutover, `aud`/`client_id` allowlists and TLS remain in #64. | All | RM-14 |
| PF-34 | PARTIAL | Audit trail | Persisted and emitted the authenticated JWT principal (`jwt.sub` for users, `SYSTEM:<client_id>` for `internal:reconcile` M2M callers) on booking and carer commands, current-state DB columns (`created_by`, `updated_by`, `booked_by`, `cancelled_by`, `completed_by`, `blocked_by`), and `BookingEvent`/`CarerEvent` (`actorId`); legacy free-text `bookedBy`/`cancelledBy`/`pulloutBy`/`blockedBy`/`unblockedBy` request fields are optional and ignored; and orchestrator rollback compensation authenticates via `internal:reconcile` M2M credentials (#26). Remaining work for a complete immutable audit trail: durable append-only command audit history (covering `unblockAvailability` deletions and historical `pulloutCarer` actors beyond `updated_by`) and atomic outbox event delivery remain tracked in RM-01 (#1) and RM-11 (#9). | All | PF-33, RM-01 |

### H. Additional product directions

These are targets, not implemented capabilities or commitments to a specific
service architecture. Connected sharing and verification follow the
single-instance pilot and its safety gate.

| ID | Status | Feature | Description | Depends on |
|---|---|---|---|---|
| PF-36 | TODO | Direct shift claim | A professional can claim an eligible shift where the provider allows it. Assignment revalidates current eligibility and availability and resolves concurrent attempts safely. | PF-07; pilot gate, RM-09 – RM-13 |
| PF-45 | PARTIAL | Product interfaces | Usable open-source provider and professional interfaces for the supported workflows, including errors and status. The first local web interface is in `web/` (`#76`). Remaining: carers taking open shifts (`#80`), real sign-in (`#64`) and an accessibility review. Separate mobile apps are not required for the first slice. | Pilot use: PF-33, PF-35 |
| PF-46 | IN PROGRESS | Shift applications | Carers can take an open shift where the care home allows it (`#80`): each care home chooses **hold** (default; first carer holds the shift in `HELD` and reserves their time until the manager accepts or declines) or **apply** (several carers wait without reserving time and the manager picks one), or **off**, with organisation defaults and per-home overrides stored in `booking-service` until `organisation-service` (`A-15`). `booking-service` is the single shift-row lock authority (`shift_requests` and `invitation_locks`); invitations and requests never run at the same time on a shift. Acceptance revalidates current eligibility, availability and shift state safely through `booking-orchestration-service`. Step 1a lands shared contracts (`BookingOpenToCarersChanged`, refusal codes, `ShiftTermsPolicy`, `internal:invitation-lock`) and consumer updates; Step 1b adds tokenized `X-Assignment-Token` blocks in `carer-service`; Step 2 adds shift requests, holds, invitation locks, time limits and settings in `booking-service`; Step 3 wires `invitation-service` to `invitation-locks`; Step 4 adds shift-request orchestration, scheduled repair, and tokenized blocks in `booking-orchestration-service`; Step 5 is in progress (the web app has the settings page; request screens are still to come). The runtime workflow remains gated off behind `sanitas.shift-requests.enabled` until Step 5 and Step 6 (end-to-end timing tests) pass. | PF-07, PF-33; pilot gate, RM-09 – RM-13 |
| PF-47 | TODO | Organisation isolation | Support independent instances and multiple organisations within one instance. Enforce authorised access throughout commands, APIs, events and projections. | PF-33, PF-35, RM-14, RM-15 |
| PF-48 | TODO | Shared professional directory | Discoverable listings within a shared instance, with organisation administration and professional control over network visibility. Keep shared profile information separate from organisation-private records. | PF-33, PF-35, PF-47 |
| PF-49 | TODO | Shared verification records | Trusted organisations record evidence with verifier, scope, date, expiry and withdrawal or revocation status. Providers assess whether evidence satisfies their requirements; Sanitas does not itself become the verifier. | PF-48, PF-52 |
| PF-50 | TODO | Connected directories | Independent instances opt in to share selected directory entries and verification records. Define identity, access, updates, withdrawal, failure handling and recovery before implementation. | PF-48, PF-49, PF-52; authenticated and encrypted cross-instance communication |
| PF-51 | TODO | Jurisdiction-aware eligibility | Keep reusable concepts separate from jurisdiction-specific rules, beginning with reviewed UK requirements. A verification is scoped to its standard and is not universal eligibility. | PF-05, RM-26 |
| PF-52 | TODO | Network trust governance | Define a network baseline for recognised verifiers and provider-specific trust choices, including disputes and revocation. Governance and the exact effect of provider choices remain open. | PF-33, PF-35 |

### I. Deferred or outside the product boundary

| ID | Status | Feature | Description |
|---|---|---|---|
| PF-37 | TODO | Exclusive invitation holds | An invitation reserves the shift for a period. |
| PF-38 | TODO | Ranking and recommendations | Rank candidates by reliability, preference, site history, cost and fairness. |
| PF-39 | TODO | Recurring bookings and templates | Generate shifts from templates or recurrence rules. |
| PF-40 | TODO | Shift swaps | Carers swap assigned shifts. |
| PF-41 | WONTFIX | Invoicing, payroll and payments | Outside the product boundary; publishing rates and recording/confirming hours remain in scope. External integrations are not currently committed. |
| PF-42 | TODO | Multi-agency marketplace | Deferred; multiple provider organisations and organisation isolation are in scope independently (PF-47). |
| PF-43 | TODO | Geofenced clock-in | Location-verified clock-in and out. |
| PF-44 | TODO | Push event stream | SSE or similar push of new eligible shifts and invitations (pull plus outbound events was chosen first). |

## 4. Target design

### 4.1 Domain model

This is the target model, not the current implementation. The local slice can
use today's single-shift `Booking` without first implementing every target
concept or renaming existing contracts.

| Concept | Notes |
|---|---|
| **Organisation** | A provider's ownership and access boundary; a deployment may contain one or multiple organisations. |
| **Facility** | Entity (PF-01). |
| **Booking** | Group of shifts: `facilityId`, reference or title, derived status. |
| **Shift** | Today's `Booking`: time, grade, qualifications, rate, location, `assignedCarerId`, `bookingId`. Lifecycle `OPEN → BOOKED → CANCELLED/COMPLETED`. |
| **Invitation** | Facility manager invites one carer: `bookingId`, `carerId`, `invitedBy`, `message`, `expiresAt`. |
| **Invitation item** | One per shift covered. States: `PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`. Per-item states give partial acceptance. |
| **Application / claim** | Different professional-initiated workflows: an application awaits a provider decision; a permitted claim requests immediate assignment. |
| **Directory listing** | A shared professional profile with organisation administration and professional visibility controls, distinct from organisation-private records. |
| **Verification** | A scoped claim recorded by a verifier, including provenance and applicable dates or revocation; the provider decides whether to rely on it. |

### 4.2 Rules

1. **Invitations enforce hard compliance while allowing targeted soft-override outreach.** A facility may invite from the advisory matching list or target a preferred carer who is absent due to a soft factor such as declared unavailability or distance preference (PF-53, Q-16). Hard legal/clinical compliance and non-overlapping booked shifts are still checked authoritatively on the write side.
2. **Assignments revalidate.** Invitation acceptance, application acceptance and claims check current eligibility, availability and shift state on the authoritative side. They must prevent conflicting assignments and recover from incomplete cross-service work; the current orchestrator does not yet guarantee this.
3. **One assignment wins.** Several invitations may be pending on one shift. Once a carer is assigned, other pending invitations become `SUPERSEDED`. Interactions with applications, claims, holds and overlapping shifts need explicit policies (Q-10).
4. **Idempotency.** Invite, respond, withdraw, apply and claim require safe retry semantics; the proposed command API uses an `Idempotency-Key`.
5. **Feeds are advisory.** Every feed response carries `projectionAsOf`; authoritative checks happen on the write side at command time.
6. **Directory sharing is controlled.** Directory discovery is separate from eligibility for a particular shift. Listing visibility, verification provenance and provider trust do not themselves authorise an assignment.

### 4.3 API surface (`/api/v1`)

These are proposed target endpoints, not current or committed contracts.
Applications, claims, directory sharing and trust APIs need separate design
once their open questions are resolved.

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

- **New events:** Phase 2 single-shift contracts `InvitationCreated`, `InvitationAccepted`, `InvitationDeclined`, `InvitationExpired`, `InvitationWithdrawn`, `InvitationSuperseded` (with Phase 4 `PF-16` extending to per-shift `InvitationItem*` events for grouped bookings).
- **Renamed events:** `BookingBooked`, `BookingPullout` and related events become `Shift*`; `BookingCreated` splits into `BookingCreated` and `ShiftCreated`. This breaks the current contract and requires versioning (PF-06, RM-21).
- **Projections:** `AvailableShiftsPerCarer` (gains an `invited` flag), `PendingInvitationsPerCarer`, `InvitationsPerBooking`, and an `EligibleCarersPerBooking` aggregate.
- **Ownership:** `invitation-service` (Phase 2, isolated `invitation_db`; see
  [ADR-0001](docs/adr/0001-service-boundaries-and-auth.md)) owns invitation state,
  delegates assignment on `ACCEPT` to `booking-orchestration-service`, and
  consumes `BookingBooked`/`ShiftBooked` events to supersede competing items.
  Assignment needs a safe cross-service path; the current orchestrator's
  best-effort compensation is not sufficient for the pilot gate.

## 5. Feature-to-foundation dependencies

| Product capability | Hard prerequisites in Part B | Why |
|---|---|---|
| Events and projections used in a real-user pilot | RM-01, RM-04, RM-05, RM-08, RM-20 | State and read models need durable delivery, safe updates and recovery; the local synthetic slice may expose documented limitations |
| Typed commands and updates | RM-03, RM-17 | No `Map<String,Object>` update payloads |
| Invitation acceptance, application acceptance or direct claim in a pilot | RM-09 – RM-13, RM-25, RM-26 | Assignment needs current eligibility and availability checks, concurrency control, recoverable coordination and safe retries |
| Per-carer and per-facility access | RM-14 | A carer may only see their own feed |
| Reason-coded `409` responses | RM-27 | Consistent error contract |
| Booking/Shift rename | RM-21, RM-24 | Event and schema migration |
| Feeds and booking-level aggregates | RM-22, RM-23 | The Redis `KEYS` scans and whole-list blobs don't scale to feeds |
| Notifications | RM-01, RM-21 | Reliable, versioned events |
| Compliance and PII | RM-15 | Special-category and personal data handling |
| Shared deployment | RM-14, RM-15, PF-33, PF-47 | Organisation isolation applies to services and projections, not just the UI |
| Connected directory and verification | PF-48 – PF-50, PF-52 | Explicit sharing, provenance, network trust and secure communication precede cross-instance discovery |

---

# Part B: Technical foundations (RM)

Production-readiness issues recorded in the backend analysis. The inventory is
retained for triage: P0 means a blocker for relevant real-user use, not that
every item must be solved before the isolated synthetic slice. Section 2
states the pilot gate; remaining items are prioritised when their workflows
or deployment risks become relevant. Verify each finding against the current
code before implementing it.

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
| RM-01 | TODO | No atomic DB write plus event publish (dual write) | `save()` and `kafkaTemplate.send()` run in one `@Transactional` method (including Phase 2 `invitation-service`). If Kafka fails or the process crashes before commit, the DB and read model diverge permanently. Needs an outbox table or CDC before real-user pilot (#1). | `booking-service/.../BookingService.java`, `carer-service/.../CarerService.java`, `invitation-service/` |
| RM-02 | DONE | Projection updates lost for "non-significant" changes | `BookingEventHandler` and `CarerEventHandler` now always persist supported field updates (`shift`, `hourlyRate`, `specialRequirements`, `firstName`, `lastName`, etc.) into `BookingData`/`CarerData` and propagate display-field updates into active Redis Hash entries (`AvailableShiftsPerCarer:*`, `EligibleCarersPerShift:*`) (#2). | `CarerEventHandler.java`, `BookingEventHandler.java`, #2 |
| RM-03 | DONE | Numeric updates and untyped fields | Write-side booking and carer updates now use strongly-typed, unknown-property-rejecting DTOs (`BookingUpdates`, `CarerUpdates`) with strict Jackson 3 numeric deserializers (`StrictBigDecimalDeserializer`, `StrictIntegerDeserializer`) rejecting quoted strings/fractional integers, normalized scale-2 positive decimal rates, and safe integral numeric handling (`DecimalValues.fromExactInteger`) in `CarerEventHandler` (#3). Replacing the remaining untyped `changedFields` maps in Kafka `BookingModified`/`CarerUpdated` payloads is tracked with the v1 event schema redesign in `#29` (`RM-21`). | `shared/.../util/`, `booking-service/.../dto/BookingUpdates.java`, `carer-service/.../dto/CarerUpdates.java`, `CarerEventHandler.java`, #3, #29 |
| RM-04 | DONE | Redis read-modify-write on whole-list JSON blobs, no locking | Replaced whole-list JSON string blobs for `AvailableShiftsPerCarer:{carerId}` and `EligibleCarersPerShift:{bookingId}` with per-entry Redis Hashes (`HSET`/`HDEL` keyed by booking/carer ID) shared via `ProjectionRedisKeys`, and serialized cross-topic `BookingEventHandler` / `CarerEventHandler` mutations within a `view-maintenance-service` instance via `ProjectionMutationLock` so carer snapshots cannot overwrite concurrent `BookingBooked` or `BookingCancelled` updates (#18). Multi-instance horizontal scaling will add distributed Redis coordination in Phase 3 / Pre-Pilot. | `ProjectionRedisKeys.java`, `ProjectionMutationLock.java`, `ViewProjectionService.java`, `ReadProjectionService.java`, #18 |
| RM-05 | TODO | Handlers not idempotent or ordered | `eventId` is generated but never used for deduplication. `BookingModified` or `BookingBooked` arriving before `BookingCreated` is silently dropped and never retried. No versioning or sequence check. | event handlers |
| RM-06 | DONE | Projection rebuild re-opens booked shifts | `BookingProjection` now persists `status` (`OPEN`/`BOOKED`) and `assignedCarerId`; `BookingBooked` clears open candidate entries and records `BOOKED`, `BookingModified` never re-opens `BOOKED` shifts, and `CarerEventHandler` (`NewCarer`/`CarerUpdated`) evaluates only `OPEN` bookings while preserving existing `BOOKED` assignments and overlap checks (#44). | `EligibilityRulesEngine.java`, `BookingEventHandler.java`, `CarerEventHandler.java`, #44 |
| RM-07 | DONE | Pullout restoration is wrong | `restoreCarerEligibilityAfterFreedWindow` (used by both `BookingPullout` and cancelling a `BOOKED` shift in `BookingCancelled`) now evaluates authoritative projected `BookingData.isOpen()` and remaining booked-shift overlap checks rather than `anyMatch(c -> true)`, restoring `OPEN` shifts even when they currently have zero eligible carers while never restoring `BOOKED` or cancelled/completed shifts (#5). | `BookingEventHandler.java`, #5 |
| RM-08 | PARTIAL | 24h TTL on authoritative projection data | Removed the silent 24-hour TTL from `CarerData:*`, `BookingData:*`, `AvailableShiftsPerCarer:*`, and `EligibleCarersPerShift:*` so projections persist until explicitly removed by lifecycle/erasure events (`BookingCancelled`, `BookingCompleted`, `CarerDeleted`) (#6). Automated rebuild/backfill from authoritative write databases after Redis loss remains for the Pre-Pilot Gate. | `ViewProjectionService.java`, #6 |
| RM-09 | DONE | No optimistic locking on write entities | Added `@Version` optimistic locking (`version BIGINT NOT NULL DEFAULT 0` via Flyway `V3`) on both `Booking` and `Carer`, flushed mutating writes (`saveAndFlush`) before Kafka emission so losing concurrent mutations cannot emit phantom events, mapped `OptimisticLockingFailureException`/`OptimisticLockException` to HTTP `409 Conflict` RFC 9457 `ProblemDetail`, and verified competing `bookCarer`/`updateBooking`/`cancelBooking`/`completeBooking` races with multi-threaded concurrency tests (#7). | `Booking.java`, `Carer.java`, `BookingService.java`, `BookingApiExceptionHandler.java`, `V3__booking_optimistic_locking.sql`, #7 |
| RM-10 | DONE | Availability overlap check races | Enforced half-open `[startTime, endTime)` overlap checks (`startTime < :endTime AND endTime > :startTime`, permitting back-to-back shifts) in `CarerAvailabilityBlockRepository`, serialized carer mutations (`blockAvailability`, `unblockAvailability`, `updateCarer`) via `@Lock(LockModeType.PESSIMISTIC_WRITE)` on the `Carer` row plus `@Version` (Flyway `V3`), added PostgreSQL `btree_gist` `EXCLUDE USING gist (carer_id WITH =, tsrange(start_time, end_time, '[)') WITH &&)` via vendor migration `db/vendor/postgresql/V4__carer_availability_overlap_exclusion.sql`, mapped constraint and lock conflicts to HTTP `409 Conflict`, and added boundary + multi-threaded concurrency tests (#8). | `CarerService.java`, `CarerRepository.java`, `CarerAvailabilityBlockRepository.java`, `V3__carer_optimistic_locking.sql`, `db/vendor/postgresql/V4__carer_availability_overlap_exclusion.sql`, #8 |
| RM-11 | TODO | Saga is in-memory and best-effort | Orchestration is two HTTP calls plus a compensating call. A crash between phases leaves the booking `BOOKED` with no availability block. Compensation emits extra `BookingBooked` or `BookingPullout` events that the read model processes. The orchestrator now checks availability before booking and re-reads the booking after blocking, and orchestrated cancellation releases the block, but a crash or failed re-read can still leave these out of step. Compensation now uses system reconciler M2M credentials (`internal:reconcile`, #26), but there is still no durable saga log (`orchestration_db`), retry queue or crash reconciliation (#9). | `BookingOrchestrationService.java` |
| RM-12 | DONE | Orchestrator trusts client-supplied times | `BookingOrchestrationService.assignCarerToBooking` now books the shift first (`OPEN -> BOOKED`), loads and verifies the authoritative booking (`status == BOOKED` and `assignedCarerId == carerId`, returning `409 Conflict` without compensating if state changed) and shift `startTime`/`endTime` from `booking-service` (`GET /api/bookings/{bookingId}`), and blocks carer availability using those authoritative times. `AssignCarerRequest.startTime`/`endTime` are optional and fully ignored for backwards compatibility (#27). Tokenized compensation and timed-out write reconciliation remain tracked in `#10` (`RM-13`) and `#9` (`RM-11`). | `BookingOrchestrationService.java`, `BookingServiceClient.java`, `AssignCarerRequest.java`, `BookingSummary.java`, #27 |
| RM-13 | DONE | Retries on non-idempotent calls and business errors | Classified downstream errors into retryable infrastructure failures (`5xx`, `408`, `429`, timeouts) vs. non-retryable business `4xx` (`*ClientException`) across `BookingServiceClient` and `CarerServiceClient`; configured Resilience4j retries (`maxAttempts: 3`, `waitDuration: 200ms`) and circuit breakers to record/retry only transient failures while ignoring business `4xx` and failing fast on open circuit breakers; added durable `Idempotency-Key` tables (`V4__booking_idempotency_and_assignment_token.sql`, `V5__carer_idempotency_records.sql`), tokenized compensation (`X-Assignment-Token`), Phase 1 timed-out `/book` tokenized cleanup pullout, Phase 2 timeout cleanup `unblockAvailability`, removal `unblock` 404 satisfaction, and explicit `500 outcome=UNKNOWN` surfacing for uncertain removal pullout/unblock or failed cleanup (#10). Remaining pre-pilot boundaries: replays represent previously accepted writes without re-emitting Kafka events (atomic event delivery requires transactional outbox `#1`); client-supplied orchestrator keys are single-use after a compensated failure (callers must send a fresh key until saga-level state lands in `#9`); late commits from still-in-flight timed-out writes after cleanup `409`, distinguishing carer-vs-block `404`, non-retryable lock-timeout `409` (`#8`), durable crash-recovery reconciliation, and idempotency-record retention/pruning remain tracked in `#9` (`RM-11`) and `#66` (`RM-33`). | `IdempotencyKeys.java`, `BookingServiceClient.java`, `CarerServiceClient.java`, `BookingOrchestrationService.java`, `BookingService.java`, `CarerService.java`, #10, #1, #9 |

---

### P0: Security and compliance

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-14 | PARTIAL | No authentication or authorization | Baseline OIDC JWT resource-server authentication, role-based access control (`ORG_ADMIN`, `FACILITY_MANAGER`, `CARER`), sanitized RFC 9457 `401`/`403` `ProblemDetail` handlers, Dual-JWT service-to-service enforcement (`PathPatternRequestMatcher`-backed `X-Service-Authorization` with `internal:orchestrate` or role-free reconciler `internal:reconcile` blocking direct `/book`, `/pullout`, `/availability/block`, and `/availability/unblock` bypass), resource ownership/tenancy scoping (`org_id`/`facility_ids`/`carer_id`, `PF-33` / #25), JWT-backed unspoofable audit actors + system-credential reconciler compensation (`PF-34` / #26), and the `local`-only loopback-guarded `dev-auth-server` (`127.0.0.1:8009`) are implemented across `booking-service`, `carer-service`, `read-api-service`, and `booking-orchestration-service` (#11, #25, #26, ADR-0001). Pre-pilot boundaries still open: `client_id`/`azp` allowlists, `aud` validation, Keycloak cutover, TLS, and actuator hardening remain in #64/#12. | `shared/.../security/`, `*/config/*SecurityConfig.java`, `dev-auth-server/`, #11, #25, #26, #64 |
| RM-15 | PARTIAL | Personal data exposed and replicated | Stripped `email`, `phone`, and raw `visaStatus` from Kafka events (`NewCarer`, `CarerUpdated`) and Redis projections (`CarerData:*`, `EligibleCarerDto`), replacing raw visa strings in matching with derived `WorkAuthorization` (`UNRESTRICTED`/`RESTRICTED`/`NONE`), suppressing Kafka emission for contact-only edits, and adding `ORG_ADMIN`-only `DELETE /api/carers/{id}` emitting `CarerDeleted` to purge all Redis projections (#53, #61). Formal retention schedules, encrypted infrastructure/at-rest storage, and legal erasure procedures across historical backups/logs remain for the Pre-Pilot Gate (#12, #66). | `CarerService.java`, `NewCarer.java`, `CarerUpdated.java`, `CarerDeleted.java`, `EligibleCarerDto.java`, `CarerEventHandler.java`, #53, #61 |
| RM-16 | TODO | Committed credentials and exposed infrastructure | Development database passwords are hard-coded in `application.yml` and `docker-compose.yml`. Redis has no auth, Kafka is plaintext, and DB, Redis and Kafka ports are published. `kafka-ui` and `redis-commander` use `:latest` with no auth. Actuator `health` has `show-details: always`; the orchestrator exposes `metrics`, `prometheus` and `circuitbreakers` unauthenticated. | `docker-compose.yml`, `*/application.yml` |
| RM-17 | DONE | Input validation largely missing | Bean Validation constraints (`@NotNull`, `@NotBlank`, `@Email`, `@Size`, `@DecimalMin`, `@Digits`, `@Min`/`@Max`, `@AssertTrue` `endTime > startTime`) and bounded path/query parameter validation are enforced across `BookingController`, `CarerController`, `BookingOrchestrationController`, and `ReadApiController`, plus defensive service-layer checks, returning RFC 9457 `ProblemDetail` validation errors (#13). | `*/controller/*Controller.java`, `*/dto/`, #13 |
| RM-18 | DONE | Entities exposed as the API contract | `BookingController` and `CarerController` now return dedicated immutable response DTOs (`BookingResponse`, `CarerResponse`, `CarerAvailabilityBlockResponse`) instead of JPA entities, and list endpoints (`GET /api/bookings`, `GET /api/carers`) return bounded `PageResponse<T>` pages (`page >= 0`, `1 <= size <= 100`, default `page=0, size=20`) (#28). | `shared/.../dto/PageResponse.java`, `booking-service/.../dto/`, `carer-service/.../dto/`, #28 |
| RM-19 | TODO | No rate limiting, CORS policy, TLS or request size limits | Also: `pids/*.pid` files are tracked in git despite being listed in `.gitignore`. | all services, `pids/` |

---

### P1: Resilience, messaging and data

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-20 | TODO | No Kafka consumer error handling | No `DefaultErrorHandler`, dead-letter topic, backoff or `ErrorHandlingDeserializer`. One malformed message (poison pill) makes the listener loop forever, and any exception blocks that partition. | `view-maintenance-service` |
| RM-21 | DONE | Event schema and topic handling | Upgraded booking and carer events to a clean v1 envelope (`schemaVersion=1` with fail-closed consumer version checks, `eventId`, full-precision UTC `Instant occurredAt`, strictly monotonic `aggregateVersion` with intentional gaps when private contact-only carer edits omit Kafka events, authenticated `actorId`), removed redundant `eventType` and untyped `changedFields` maps in favour of typed `BookingChanges`/`CarerChanges`, added explicit `NewTopic` beans across producers and `view-maintenance-service` (`booking-events`, `carer-events`, configurable partitions/replicas, default `3`/`1` locally) with `auto-offset-reset: earliest`, enabled reliable Kafka producer defaults (`acks=all`, `enable.idempotence=true`, `retries=10`, bounded delivery/request timeouts), and migrated shift & availability `startTime`/`endTime` across entities, PostgreSQL `TIMESTAMPTZ` + `tstzrange` Flyway migrations (`V7`/`V8`), DTOs, Kafka events, Redis projections, Read API expiry filtering, and Python scripts from zone-less `LocalDateTime` to UTC `Instant` (#29). Production multi-broker RF=3 topic sizing remains in `#66`; `Booking*` → `Shift*` rename remains in `PF-06` (Phase 3). | `shared/.../events/`, `BookingKafkaConfig.java`, `CarerKafkaConfig.java`, `ViewMaintenanceKafkaConfig.java`, `V7__booking_shift_times_utc.sql`, `V8__carer_availability_times_utc.sql`, #29 |
| RM-22 | PARTIAL | Redis access pattern | Replaced blocking `redisTemplate.keys("Prefix:*")` scans with persistent `Index:Carers` / `Index:Bookings` Redis Sets and moved projection lists to per-entry Redis Hashes (`HSET`/`HDEL`) (#18, #35). Scalable feed secondary indexing (avoiding O(N) fan-out across all org entities on create) and Redis HA remain for Phase 3 (`#35`). | `ProjectionRedisKeys.java`, `ViewProjectionService.java`, #18, #35 |
| RM-23 | PARTIAL | Read API has no staleness signal | Phase 1 dev/UI slice delivered in `#36`: all Read API list endpoints now return deterministically ordered, bounded `PageResponse<T>` pages (`page >= 0`, `1 <= size <= 100`, default `page=0, size=20`), missing projections return RFC 9457 `404 Not Found` (distinguished from `200 OK` empty pages for known entities with zero matches and `503` for orphaned metadata), past `OPEN` shifts (`endTime <= now`) are filtered from both feeds, and `GET /api/read/health` executes a real Redis `PING` check returning `200 UP` or `503 DOWN`. Projection freshness/version timestamps (`projectionAsOf`) and consumer lag metrics remain for Pre-Pilot / Phase 8 (`RM-31`, `PF-07`). | `ReadProjectionService.java`, `ReadApiController.java`, #36 |
| RM-24 | DONE | No schema management | `booking-service`, `carer-service`, and `invitation-service` use Flyway 12.11 (`spring-boot-starter-flyway` + `flyway-database-postgresql`) with `ddl-auto: validate`, `V1` baseline migrations, `V2+` domain `NOT NULL`/`CHECK`/`FOREIGN KEY`/`UNIQUE`/partial-unique constraints and query indexes, plus `baseline-on-migrate` (`baseline-version: 1`) on pre-Flyway schemas (#15). | `booking-service/src/main/resources/db/migration/`, `carer-service/src/main/resources/db/migration/`, `invitation-service/src/main/resources/db/migration/`, #15 |
| RM-25 | PARTIAL | Domain state machine incomplete | Phase 1 state-machine slice delivered in `#30`: enforced legal `BookingStatus` transitions (`OPEN -> BOOKED`, `BOOKED -> OPEN` on pullout, `OPEN\|BOOKED -> CANCELLED` clearing `assignedCarerId` while preserving `previouslyAssignedCarerId` on `BookingCancelled`, and `BOOKED -> COMPLETED` via `POST /api/bookings/{id}/complete` emitting `BookingCompleted` to remove active projections), blocked all `updateBooking` edits unless `OPEN`, added validated `startTime`/`endTime` updates on `OPEN` bookings with fail-fast `BookingEventHandler` timestamp parsing and booked-shift overlap checks, added `CarerStatus` updates (`PUT /api/carers/{id}/status` & `CarerUpdates.status`), blocked `blockAvailability` for non-`ACTIVE` carers (while allowing `unblockAvailability`), preserved `CarerData` and `BOOKED` shifts across carer status recalculations, and enforced fail-closed `CarerStatus == ACTIVE` in `EligibilityRulesEngine`. Remaining split scope is tracked in: `#7`/`#8` (concurrent mutation locking & overlap exclusion), `#11`/`#25` (locking down direct `bookCarer` bypasses so assignments go through orchestration/auth), `#9` (orchestrated cancellation releasing carer availability blocks & reconciliation), `#57` (`PF-29` completion timing & worked-hours confirmation, after UTC `Instant` in `#29`), `#54` (`RM-26` real eligibility/availability matching), and `#47`/`#48` (Phase 5 write-side compliance revalidation). | `Booking.java`, `BookingService.java`, `Carer.java`, `CarerService.java`, `EligibilityRulesEngine.java`, `BookingEventHandler.java`, `CarerEventHandler.java`, #30 |
| RM-26 | DONE | Eligibility rules engine is mocked | Replaced all `hashCode()` and `Math.random()` placeholders with pure, deterministic **D-17** `EligibilityRulesEngine.evaluate(CarerProjection, CarerScheduleSummary, BookingProjection)` returning structured `EligibilityEvaluation` outcomes separating hard eligibility (organisation, `OPEN` shift, `ACTIVE` carer, grade, mandatory qualifications, fail-closed `WorkAuthorization`, and hard platform catchment radius `PLATFORM_CATCHMENT_RADIUS_MILES`, default `50` statute miles), hard availability (half-open `[startTime, endTime)` booked overlaps), and soft preferences (carer-narrowed `maxTravelDistance`, `DISTANCE_UNAVAILABLE`). Added optional WGS84 `latitude`/`longitude` on `Booking` (Flyway `V6`) and `Carer` (Flyway `V7`) with null-safe bird's-flight Haversine miles (`GeoCoordinates`), coarsening carer coordinates to 2 decimal places (`~0.5` mi) in Kafka/Redis while preserving exact coordinates in `carer_db`, and standardized `distanceMiles` across projection DTOs (#54). Geocoding/PostGIS, write-side compliance revalidation (`#47`/`#48`), and full UK legal compliance rules remain in Phase 3/5 (`PF-01`, `PF-20`–`PF-25`, `PF-51`). | `GeoCoordinates.java`, `EligibilityRulesEngine.java`, `BookingEventHandler.java`, `CarerEventHandler.java`, #54 |
| RM-27 | DONE | Error handling | Shared domain exceptions (`ResourceNotFoundException`, `DomainConflictException`, `DomainValidationException`, `DownstreamServiceException`) and `@RestControllerAdvice` handlers (`BaseApiExceptionHandler`) now return RFC 9457 `application/problem+json` (`ProblemDetail`) responses with sanitized details, `correlationId`, and `timestamp` across `booking-service`, `carer-service`, `booking-orchestration-service`, and `read-api-service`, mapping validation (400), not-found (404), conflict/data-integrity (409), unavailable/upstream (503/502), failed-compensation unknown outcome (500 `outcome=UNKNOWN`), and unexpected errors (500) without exposing stack traces, SQL errors, or PII (#16). | `shared/.../error/`, `*/controller/*ApiExceptionHandler.java`, #16 |
| RM-28 | DONE | Orchestration module wiring | Root `build.gradle.kts` unifies Spring Boot plugin wiring for `booking-orchestration-service` with `spring-boot-starter-aspectj` so Resilience4j 2.4.0 `@CircuitBreaker` and `@Retry` AOP proxies are active; verified end-to-end with WireMock integration tests proving transient `5xx`/timeout retries with identical `Idempotency-Key`, zero retries and zero circuit-breaker failure counting on `4xx`, breaker opening on repeated `5xx`, open-breaker fast-fail without retry, and rollback bypassing forward circuit breakers (#17, PR #94). | `build.gradle.kts`, `booking-orchestration-service/build.gradle.kts`, `booking-orchestration-service/src/main/resources/application.yml`, `BookingOrchestrationIntegrationTest.java`, #17 |

---

### P1: Observability and operations

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-29 | TODO | Metrics and Redis config wrong or absent | `management.metrics.export.prometheus.enabled` is the Boot 2 property and there is no `micrometer-registry-prometheus`, so `/actuator/prometheus` won't exist. `spring.redis.*` is the old prefix (Boot 3 uses `spring.data.redis.*`), so timeout and pool settings are likely ignored; the pool also needs `commons-pool2`. Other services expose only `health,info,metrics`. | `*/application.yml` |
| RM-30 | PARTIAL | No tracing, structured logging or correlation ID | Application and Resilience4j log levels now default to `INFO`, logs omit raw event payloads, downstream error bodies, and personal fields (`BookingEvent`/`CarerEvent` `toString()` exposes only `eventType` and `eventId`), and validated `X-Correlation-Id` headers propagate into SLF4J `MDC` across HTTP requests, `WebClient` orchestration calls, and Kafka record headers (#56). Distributed tracing and structured JSON log encoding remain follow-up observability work. | `shared/.../logging/`, event handlers, `*/application.yml`, #56 |
| RM-31 | TODO | No probes, graceful shutdown or lag monitoring | No liveness or readiness probes, health groups, graceful shutdown config, DLQ monitoring or consumer lag metrics. | all services |
| RM-32 | TODO | No Dockerfiles, CI/CD or deployment manifests | Services start via `nohup ./gradlew bootRun` in `start.sh`. Compose has no healthchecks or `depends_on` conditions. Kafka is ZooKeeper-mode `cp-kafka:7.4` with a local-only advertised-listener setup. | `start.sh`, `docker-compose.yml` |
| RM-33 | TODO | Hardcoded config | Hosts and ports are `localhost`; no profiles (`application-prod.yml`), no externalized secrets, no environment overrides (contradicts guideline #6). | `*/application.yml` |
| RM-34 | DONE | Reproducible Gradle build | The Gradle 9.9.4 wrapper is tracked with verified distribution and wrapper-JAR SHA-256 checksums, `./gradlew build` passes cleanly across all 8 modules on Java 25 LTS, and PR CI runs build, wrapper validation, and stack security checks on `pull_request`. Network shares may still require local build outputs and cache. | `gradle/wrapper/`, `.github/workflows/dependency-and-security-review.yml`, `start.sh`, #74, #89, #93 |
| RM-35 | PARTIAL | Dependency hygiene | Upgraded the stack to Java 25 LTS, Spring Boot 4.2.1 BOM, Gradle 9.9.4, Resilience4j 2.4.0, WireMock 5.0.3, Apache Kafka 4.4.0 KRaft, Redis 8.12 (`8.12.2-alpine`), and PostgreSQL 18 (`18.7-alpine`, with PG 18 `/var/lib/postgresql` volume layout), removed outdated BOM overrides, pinned immutable Compose digests, and added automated OSV (0 Maven advisories) + Dependabot + weekly Trivy scans (#93 / PR #94). Containerized service Dockerfiles, blocking production image gates, and SBOM/signing remain in Phase 9 (#67). | `build.gradle.kts`, `docker-compose.yml`, `.github/workflows/`, `docs/STACK_UPGRADE_REVIEW.md`, #67, #93 |

---

### P2: Code quality and maintainability

| ID | Status | Issue | Description | Where |
|---|---|---|---|---|
| RM-36 | TODO | Duplicated and oversized code | Copy-pasted `if (updates.containsKey(...))` chains. `BookingEventHandler` is 522 lines with a repeated read, mutate, write pattern. Redis key prefixes are duplicated as strings in `ReadProjectionService` and `ViewProjectionService`. `calculateDistance` is duplicated. Hand-written getters and setters on entities and DTOs (use Lombok or records). | multiple |
| RM-37 | TODO | Entities set `id` and `createdAt` in the no-arg constructor | Every JPA load generates a throwaway UUID and timestamp. `save()` does a `SELECT` first (merge) on insert. `CarerAvailabilityBlock` uses `@GeneratedValue` while `createdAt` is set manually. `updatedAt` is only set by `@PreUpdate` and stays null on insert. | `Booking.java`, `Carer.java`, `CarerAvailabilityBlock.java` |
| RM-38 | TODO | Transaction and injection style | Redundant `@Autowired` on constructors. `@Transactional` on the whole service class, including reads with no `readOnly = true`. `spring.jpa.open-in-view` not disabled. | services |
| RM-39 | TODO | JPA details | `@ElementCollection` qualifications use a `List` with no ordering or uniqueness. Qualification lookups use a `JOIN` with no index. `@NotNull` is declared but `@Column(nullable = false)` is not, so the DB doesn't enforce it. Money is a plain `BigDecimal` with no precision, scale or currency. | domain classes |
| RM-40 | TODO | Test coverage minimal | Three test classes (`BookingServiceTest` 2 tests, `EligibilityRulesEngineTest` 3). None for carer-service, read-api, event handlers, orchestrator or controllers, and no integration tests (Testcontainers for Kafka, Postgres, Redis). Saga failure paths are untested. No coverage tooling, linting or static analysis (Checkstyle, SpotBugs, Sonar). | `*/src/test` |
| RM-41 | PARTIAL | Repo hygiene | Replaced and removed the 4 legacy repo-root test data scripts (`generate-test-data.py`, `generate-test-data.sh`, `generate-test-data-simple.sh`, `validate-test-data.py`) with deterministic, stdlib-only, strictly loopback-only, auth-aware `scripts/generate-synthetic-data.py` + unit tests (#114), and updated `scripts/verify-phase0-e2e.py` and `start.sh`/`stop.sh` for `dev-auth-server`. Remaining hygiene items (doc consolidation, `.vscode/`, guarding `cleanup-datastores.sh`) remain tracked in `#73`. | `scripts/`, repo root, #114, #73 |

---

# Part C: Decisions and open questions

## Decisions made

| ID | Decision | Effect |
|---|---|---|
| D-01 | A **Booking** is a group that contains **Shifts**; today's `Booking` is renamed `Shift`. | PF-02, PF-06 |
| D-02 | **Accepting** an invitation requests immediate assignment after authoritative revalidation. Eligible-carer lists are advisory; directory discovery is separate from shift eligibility. | PF-10, PF-12, PF-14, PF-48 |
| D-03 | For a booking-level invitation, the carer **accepts or declines each shift separately** (partial acceptance). | PF-16 |
| D-04 | Carers receive shifts and invitations by **pull** (REST feed and inbox with change cursors). **Outbound notification events** come later (PF-26). An SSE push stream is deferred (PF-44). | PF-07, PF-08, PF-26 |
| D-05 | Eligibility reads are **advisory**; every assignment is re-validated on the write side. | section 4.2 |
| D-06 | Providers publish shifts directly. Sanitas serves provider staffing, not patient-to-professional matching or an agency-only workflow. Resolves Q-01. | PF-01 – PF-04 |
| D-07 | Invitations, provider-decided applications and direct claims are all in scope; permitted workflows and their interactions need policy decisions. | PF-11 – PF-15, PF-36, PF-46 |
| D-08 | Support both independent instances and shared deployments; independent instances can opt in to connect directories. Shared deployment does not require an agency marketplace. | PF-47, PF-48, PF-50 |
| D-09 | Use an internationally reusable core with UK-specific rules first. Resolves Q-02. | PF-51 |
| D-10 | Publish rates and record/confirm hours; invoicing, payroll and handling payments are outside the product boundary. Resolves Q-03. | PF-04, PF-29, PF-41 |
| D-11 | Usable open-source interfaces are part of the product alongside the APIs. | PF-45 |
| D-12 | Organisations administer professional profiles with professional involvement in listing and sharing controls; a shared directory is in scope. Exact approval and withdrawal rules remain open. | PF-48 |
| D-13 | Trusted organisations record and share verifications. A network baseline and provider-specific choices form a hybrid trust model; Sanitas itself is not the verifier. | PF-49, PF-52 |
| D-14 | Build a local synthetic end-to-end slice first; authentication, authorisation, secure deployment and assignment reliability are gates before real-user or externally reachable use. | section 2 |
| D-15 | Use a **phased multi-service architecture** with strict database-per-service isolation and just-in-time module creation ([ADR-0001](docs/adr/0001-service-boundaries-and-auth.md)): harden the existing 5 services in Phase 1 (`orchestration_db` added for `#9`), then introduce `invitation-service` (Phase 2), `organisation-service` owning `Organisation` + `Facility` (Phase 3), `compliance-service` + `shared-eligibility` pure rule library (Phase 5), `directory-service` isolated from private `carer_db` (Phase 6–7), and `notification-service` async consumer (Phase 8). Obtain owner confirmation when adding each new Gradle module at phase start. | #78, PF-01, PF-11, PF-20, PF-27, PF-47, PF-48 |
| D-16 | All HTTP services act as **vendor-neutral OIDC JWT Resource Servers** enforcing RBAC and resource scoping at owning boundaries, with **Dual-JWT service-to-service auth** (forwarded `User JWT` + cached OAuth2 `client_credentials` `M2M JWT` carrying `internal:orchestrate`, `internal:reconcile`, or `internal:invitation-assign`) blocking both direct-service bypass and confused-deputy escalation ([ADR-0001](docs/adr/0001-service-boundaries-and-auth.md)). PR CI stays container-free; local Phase 1 and Phase 2 development (including the local Web UI `#76`) uses `dev-auth-server` under the `local` profile (`127.0.0.1:8009`), switching via `OIDC_ISSUER_URI` to **Keycloak** (or an external OIDC provider) at the **Pre-Pilot Hardening Gate (`#64`)** before any real users or externally reachable deployment. | #78, RM-14 (#11), PF-33 (#25), PF-34 (#26), #64 |
| D-17 | **Eligibility vs. Availability & Soft Preferences boundary** (resolves Q-16): evaluate candidate matching on two orthogonal axes with hard vs. soft tiers: **(1) Hard Eligibility (Compliance & Platform Catchment — non-overridable; target write-enforced, with `OPEN` status, `ACTIVE` carer, and tenancy write-enforced in Phase 1 and the orchestrator now also checks grade, qualifications, work authorization and catchment before booking, while enforcement inside the owning write services remains planned in Phase 2–5 `#37`/`#47`/`#48`):** organisation boundary, `OPEN` shift status, `ACTIVE` carer status, clinical grade, mandatory qualifications, right-to-work/visa validity, facility hard rules/blocklists, the **platform-wide catchment radius** (UK-first statute **miles**, configurable via `PLATFORM_CATCHMENT_RADIUS_MILES`, default `50` miles — hospitals/care homes search within this catchment and distances beyond it are hard-excluded whenever coordinates are present), shift-time document expiry (`PF-21`), and stateful schedule-aware legal caps including UK Student visa weekly hour limits (Mon–Sun term-time cap + verified vacation calendar, with external-employer attestation caveat) and statutory working-time/rest limits (`PF-24`, `PF-51`). **(2) Hard Availability (Committed Schedule — non-overridable, write-enforced):** non-overlapping booked `CarerAvailabilityBlock` intervals (`RM-10`); serialized under `carer-service`'s per-carer `PESSIMISTIC_WRITE` lock so both interval overlaps and weekly hour caps stay race-free under concurrent assignments. **(3) Soft Availability & Soft Preferences (carer-controlled, overridable via targeted invite):** carer-declared unavailable days/leave (`PF-23`), carer-narrowed `maxTravelDistance` (when unset, inherits the platform catchment radius; carers may only narrow it below the platform setting, never exceed it), `DISTANCE_UNAVAILABLE` when coordinates are absent and location labels differ (kept soft until Phase 3 `PF-01` facility geocoding makes coordinates standard), and soft shift preferences. Composition: `canAssign = hardEligible && hardAvailable`; targeted invite candidates (`PF-53`/`PF-54`) = `hardEligible && hardAvailable` with structured soft-exclusion reasons; default feed = `hardEligible && hardAvailable && softEligible && softAvailable`. Pure deterministic rules evaluate `(CarerCompliance, CarerScheduleSummary, CandidateShift)` via `HardEligibilityEvaluator` across both projections and future write-side revalidation. | RM-26 (#54), PF-21 (#48), PF-23 (#50), PF-24 (#51), PF-25 (#52), PF-51 (#82), PF-53 (#90), PF-54 (#91) |

## Open questions

| ID | Status | Question | Assumed for now |
|---|---|---|---|
| Q-04 | RESOLVED | Can a shift have several pending invitations at once, or should an invite hold the shift exclusively? | Resolved for Phase 2: multiple `PENDING` invitations per shift are allowed; first `ACCEPT` wins and competing pending invitations transition to `SUPERSEDED` (exclusive holds remain deferred in `PF-37`) |
| Q-05 | RESOLVED | Default and maximum invitation expiry (e.g. a cap relative to shift start). | Resolved for Phase 2: default `24h` from creation capped at `booking.startTime`; custom `expiresAt` must satisfy `now + 15m <= expiresAt <= min(now + 7d, booking.startTime)`; invites rejected with `409 SHIFT_ALREADY_STARTED` when `booking.startTime <= now + 15m` |
| Q-06 | RESOLVED | Limits on invitations per shift or per carer to prevent spam. | Resolved for Phase 2: max `1` active `PENDING` invitation per `(shiftId, carerId)` (enforced via PostgreSQL partial unique index) and max `20` active `PENDING` invitations per shift (configurable) |
| Q-07 | RESOLVED | Is a carer's decline reason visible to the facility, and can the facility re-invite after a decline? | Resolved for Phase 2: optional `declineReason` is visible to the facility; facility may re-invite after `DECLINED`, `EXPIRED`, or `WITHDRAWN` |
| Q-08 | RESOLVED | Can a carer withdraw after accepting (today's pullout), and with what notice rules? | Resolved for Phase 2: post-accept pullout uses existing `remove-carer` flow; `#57` rejects pullout/cancel with `409 TIMESHEET_ALREADY_SUBMITTED` once worked hours are submitted; late-cancellation notice rules remain in Phase 8 (`PF-30`) |
| Q-09 | RESOLVED | Carer engagement: do carers use their own login and accept flow from day one, or does an admin act on their behalf at first? | Resolved for Phase 2: carers log in themselves (`ROLE_CARER`) to view their invitation inbox, accept/decline, view assigned shifts, and submit worked hours; direct `ROLE_CARER` `assign-carer` is blocked (`403`) except via `invitation-service` Dual-JWT (`internal:invitation-assign`) |
| Q-10 | RESOLVED | Which invitation, application and claim workflows may a provider enable for a shift, and how do competing attempts and holds interact? | Resolved for `#80` (`PF-46`, decisions of 2026-12-30): each care home selects **hold** (default: first carer holds the shift in `HELD` with reserved time, 12h or 60m when starting within 24h, capped at shift start), **apply** (multiple applicants wait up to 48h without reserving time; manager picks one), or **off**, inheriting organisation defaults (`1` waiting request per carer by default, configurable up to `5`; latest request cutoff default `15m` before start). Invitations and requests never run concurrently on the same shift: `booking-service` serializes both on the shift row (`SELECT ... FOR UPDATE`), hides held/invited shifts from other carers via `BookingOpenToCarersChanged`, refuses invitations while carers are waiting (unless atomically using *decline waiting and invite*), and closes waiting requests on material shift changes (same rule as invitations: time, place, role, qualifications, shift type, or lower pay). Declined carers cannot re-request the same shift unless terms change or they were declined only to invite someone else. Direct claims without manager review (`PF-36`) remain deferred. |
| Q-11 | OPEN | What can a professional and an organisation each approve, edit, publish, withdraw or dispute on a listing? What happens to private records after withdrawal? | Joint control; exact permissions and retention unset |
| Q-12 | OPEN | Who governs the network trust baseline, how are verifiers recognised or removed, and can providers add to or only narrow that baseline? | Hybrid network baseline and provider choices |
| Q-13 | OPEN | How do instances establish identity, discover peers, exchange only authorised data, and handle updates, revocation and disconnection? | Opt-in connection; mechanism unset |
| Q-14 | OPEN | What is the smallest UK pilot's supported eligibility policy, and who reviews the legal and professional requirements and exceptions? | UK first; no production rule set assumed |
| Q-15 | RESOLVED | Which product interface and accessibility requirements are essential for the first pilot? | Resolved for Phase 2 (`#76` / `PF-45`): React + TypeScript + Vite web app supporting local `dev-auth-server` persona login, Facility Manager workflow (shifts, eligible carers, invitations, worked-hours confirmation), and Carer workflow (eligible shifts feed, invitation inbox, My Assigned Shifts, travel-radius preference) with RFC 9457 `ProblemDetail` (`reasonCode`, `correlationId`) rendering; Keycloak login cutover and production accessibility/security hardening remain in the Pre-Pilot Hardening Gate (`#64`) |
| Q-16 | RESOLVED | Which non-match reasons may a targeted preferred-carer invitation override (e.g. declared unavailability, distance preference) versus non-overridable hard blockers (e.g. right to work, mandatory clinical qualification, overlapping booked shift)? | Resolved by **D-17**: soft availability (`PF-23`) and soft preferences (e.g. `maxTravelDistance` within SaaS/org cap) are overridable via targeted invite (`PF-53`/`PF-54`); hard eligibility (including stateful legal caps like UK Student visa weekly hours & WTR rest limits) and hard booked overlaps are never bypassed |
