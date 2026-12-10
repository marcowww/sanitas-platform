---
name: sanitas-architecture
description: Use when changing Sanitas service boundaries, commands, APIs, domain rules, shared contracts or cross-service orchestration.
---

# Service boundaries and domain decisions

Read [AGENTS.md](../../../AGENTS.md),
[settings.gradle.kts](../../../settings.gradle.kts), and
[ADR 0001: Service Boundaries & Auth](../../../docs/adr/0001-service-boundaries-and-auth.md).
Inspect the relevant implementation before deciding where a change belongs.

## Current structure (Phase 1)

- `booking-service` (`booking_db`) owns booking writes; `carer-service`
  (`carer_db`) owns organisation-private carer and availability writes.
- `booking-orchestration-service` coordinates assignment/pullout with HTTP calls
  to those services (adding `orchestration_db` in `#9` for durable saga recovery;
  existing in-memory compensation is not yet a durable transaction).
- `shared` contains shared DTOs, event contracts, and vendor-neutral security/JWT
  helpers (never persistence or service-specific state).
- `view-maintenance-service` consumes Kafka events and maintains advisory Redis
  projections; `read-api-service` serves read-only projection queries.

## Decided future service boundaries ([ADR 0001](../../../docs/adr/0001-service-boundaries-and-auth.md))

- **Database-per-service & just-in-time module rule:** Every stateful service
  owns an isolated PostgreSQL database and Flyway history (`#15`). Create new
  Gradle modules **only when their roadmap phase starts**, with explicit owner
  confirmation before editing `settings.gradle.kts`:
  - **Phase 2:** `invitation-service` (`invitation_db`) — owns `Invitation` &
    `InvitationItem`; delegates assignment on `ACCEPT` to
    `booking-orchestration-service`; consumes `BookingBooked`/`ShiftBooked` to
    mark competing items `SUPERSEDED`.
  - **Phase 3:** `organisation-service` (`organisation_db`) — owns
    `Organisation` + `Facility`. *(In Phases 1–2, `organisationId`/`facilityId`
    UUIDs and JWT tenancy claims enforce `#25` ownership scoping.)*
  - **Phase 5:** `compliance-service` (`compliance_db`) + pure-Java
    `shared-eligibility` rule library shared between advisory projections and
    authoritative write-side revalidation.
  - **Phase 6–7:** `directory-service` (`directory_db`) — opt-in shared listings,
    verifications, and federation, strictly isolated from private `carer_db`.
  - **Phase 8:** `notification-service` (`notification_db`) — asynchronous Kafka
    consumer for push/SMS/email alerts and preferences.
- **OIDC & service-to-service auth (`#11`, `#25`, `#26`):** All HTTP services
  are vendor-neutral OIDC JWT Resource Servers (`OIDC_ISSUER_URI` + flat claims
  `sub`, `roles`, `org_id`, `facility_ids`, `carer_id`, `scope`). Orchestrated
  user commands use **Dual-JWT** (`Authorization: Bearer <user-jwt>` +
  `X-Service-Authorization: Bearer <m2m-jwt>` with `internal:orchestrate`) so
  owning services block direct-service bypass, verify user tenancy independently,
  and record unspoofable actors. PR CI stays container-free; a `local`-only
  Spring Authorization Server supports Phase 1 local dev before switching
  `OIDC_ISSUER_URI` to **Keycloak** at the Phase 1 Pilot Gate / Phase 2.

These boundaries express the target design, not proof that Phase 1 safeguards
are already implemented. Inspect the specific code and tests.

## Change procedure

1. Identify the owning service and authoritative state, the command and its
   possible outcomes, and every affected API, event and projection. An
   eventually consistent projection is advisory: revalidate correctness at
   the write side when a decision requires current state.
2. Validate inputs, authorization, and domain transitions at the owning
   boundary. Consider concurrency, retries, and failure between service calls.
   Do not assume a distributed workflow can be rolled back like a local
   database transaction.
3. Specify request and response shapes, errors and compatibility for each
   changed contract. A command may produce zero, one or several events; do
   not assume event publication and the database write are atomic until `#1`
   (transactional outbox) is in place.
4. Keep cross-service data minimal. A shared type is a contract, not a reason
   to put service-specific business logic into `shared`.
5. Before changing schemas, plan migration, mixed-version operation, rollback
   and what happens to existing events and projections. Follow
   [sanitas-events-projections](../sanitas-events-projections/SKILL.md) and
   [sanitas-testing](../sanitas-testing/SKILL.md).

## Terminology

Today's code calls a single shift a `Booking`. A future booking/shift split is
described in `ROADMAP.md` (Phase 3); do not treat it as implemented or rename
contracts without an agreed migration. Escalate unresolved product and
eligibility rules rather than inventing policy.
