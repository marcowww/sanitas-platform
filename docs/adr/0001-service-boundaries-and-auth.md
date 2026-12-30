# ADR 0001: Phased Multi-Service Boundaries, OIDC Authentication, and Service-to-Service Security

- **Status:** Accepted
- **Date:** 2026-12-10
- **Issue:** [#78](https://github.com/marcowww/sanitas-platform/issues/78)
- **Deciders:** Project Owner (`@marcowww`)

---

## 1. Context

Sanitas currently comprises five Spring Boot 4.1.3 microservices (`booking-service`, `carer-service`, `booking-orchestration-service`, `view-maintenance-service`, `read-api-service`) plus one `shared` library module on Java 25 LTS, Apache Kafka 4 (KRaft), Redis 8, and PostgreSQL 18.

Before implementing the **Phase 1 Pilot Readiness & Safety Gate** (schema migrations `#15`, durable sagas `#9`, baseline authentication `#11`, ownership scoping `#25`, audit trail `#26`, event versioning `#29`, and outbox `#1`) and **Phase 2** (`PF-11` Invitations and `PF-45` Web UI), we need binding architectural decisions on:

1. Whether upcoming domains (`Invitations`, `Organisations & Facilities`, `Identity & Access`, `Compliance Evidence`, `Shared Directory & Verification`, `Notifications`) live inside existing services or dedicated microservices, and when new Gradle modules are created.
2. User authentication (IdP choice) without slowing down fast pull-request CI (`./gradlew build` currently runs in ~45 seconds with zero Docker containers).
3. Service-to-service authentication and authorization that prevents **both** direct-service bypass (callers skipping `booking-orchestration-service`) and confused-deputy privilege escalation across organisations.

---

## 2. Decisions

### 2.1 Microservice Extraction Criteria & Phased Module Rule

Sanitas adopts a **domain-aligned multi-service architecture** subject to four rules:

1. **Extraction criteria:** A capability warrants its own microservice when it has:
   - An independent aggregate lifecycle and state machine with distinct write invariants, **or**
   - A distinct data-privacy, tenancy, or trust boundary requiring hard database separation (e.g., organisation-private carer PII vs. opt-in shared directory listings), **or**
   - A distinct operational scaling or failure-isolation profile (e.g., scheduled invitation expiry, external push/SMS/email delivery), **and**
   - Clean integration via versioned transactional-outbox Kafka events (`RM-01`, `RM-21`) or bounded orchestration without synchronous circular dependencies.
2. **Database-per-service isolation:** Every stateful write or orchestration service owns an isolated PostgreSQL database managed by its own Flyway migrations (`#15`). Cross-service database reads, shared tables, and cross-DB joins are prohibited.
3. **Just-in-time module creation:** New Gradle service modules are created **only when their roadmap phase begins** (never as empty placeholder services in earlier phases). Adding a new Gradle service module to `settings.gradle.kts` still requires owner confirmation at the start of that phase.
4. **Pure shared libraries (not services):**
   - `shared`: Versioned event contracts, read DTOs, and vendor-neutral JWT/security helpers — zero persistence or service-owned business state.
   - `shared-eligibility` (introduced when replacing mock eligibility rules / Phase 5): Pure, deterministic Java rule evaluation shared by advisory `view-maintenance-service` and authoritative write-side revalidation so read projections and command checks execute identical logic.

---

### 2.2 Target Service Ownership Topology

| Introduced | Service / Component | Datastore | Owned Aggregates & Responsibilities | Integration & Auth Boundary |
|---|---|---|---|---|
| **Existing (Harden in Phase 1)** | `booking-service` | `booking_db` (PostgreSQL) | Today's single-shift `Booking` (and Phase 3 grouped `Booking` + `Shift` split `PF-02`), worked-hours confirmation (`PF-29`), and Phase 4 (`#80` / `PF-46`) shift-row concurrency authority owning `shift_requests`, `invitation_locks`, and temporary org/home shift settings (`A-15`, moving to `organisation-service` in Phase 3). | Publishes `Booking*` (including `BookingOpenToCarersChanged`, later `Shift*`) events via outbox (`#1`). Direct `/book`, `/pullout`, and internal shift-request commands restricted to authorised orchestrator S2S calls + verified actor context; invitation lock/release endpoints restricted to `invitation-service` (`internal:invitation-lock`). |
| **Existing (Harden in Phase 1)** | `carer-service` | `carer_db` (PostgreSQL) | Organisation-private `Carer` profile, declared availability (`PF-23`), and `CarerAvailabilityBlock`. | Publishes PII-minimised `Carer*` events (including `CarerDeleted` erasure `#53`/`#61`) via outbox. `/availability/block` & `/unblock` restricted to authorised orchestrator S2S calls. |
| **Existing (Harden in Phase 1)** | `booking-orchestration-service` | `orchestration_db` (PostgreSQL, added in `#9`) | Durable assignment & pullout saga state, idempotency tracking, and reconciliation across `booking-service`, `carer-service` (and Phase 5 `compliance-service`). | Single authoritative cross-service assignment path used by direct admin assignments, Phase 2 invitation accepts (`PF-14`), and Phase 4 claims/applications (`PF-36`, `PF-46`). |
| **Existing (Harden in Phase 1)** | `view-maintenance-service` | Redis (writer) | Kafka consumer maintaining advisory Redis projections (`AvailableShiftsPerCarer`, `EligibleCarersPerShift`, and Phase 2+ invitation/booking projections). | Internal event processor; never serves public writes or acts as write authority. |
| **Existing (Harden in Phase 1)** | `read-api-service` | Redis (read-only) | Serves caller-scoped advisory shift feeds, candidate lookups, and projected views with missing/staleness metadata (`#36`). | Stateless OIDC resource server enforcing `org_id` / `facility_ids` / `carer_id` read scoping (`#25`). |
| **Phase 1 (`#11`) → Pre-Pilot Gate (`#64`)** | **OIDC Identity Provider** (`local` `dev-auth-server` → **Keycloak**) | `keycloak_db` (PostgreSQL, for Keycloak at `#64`) | User authentication, login UI, MFA, password lifecycle, role/tenancy token issuance, and OAuth2 `client_credentials` M2M clients. | External OIDC issuer discovered via `OIDC_ISSUER_URI`; Sanitas business services contain zero password or login-UI code. Local Phase 1–2 dev & UI use `dev-auth-server` (`127.0.0.1:8009`); Keycloak cutover runs at Pre-Pilot Gate `#64`. |
| **Phase 2 (`PF-11`)** | **`invitation-service`** (`127.0.0.1:8006`) | `invitation_db` (PostgreSQL, `127.0.0.1:5434`) | `Invitation` lifecycle (`PREPARING → PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`), targeted preferred-carer outreach (`PF-53`), command idempotency (`PF-19`), and scheduled expiry (`PF-15`). | Publishes `Invitation*` events (direct publish locally until `#1` transactional outbox lands at Pre-Pilot Gate). Acquires and releases shift-level `invitation_locks` on `booking-service` via `internal:invitation-lock` (`#80`). On `ACCEPT` (`PF-14`), delegates assignment to `booking-orchestration-service` via Dual-JWT (`internal:invitation-assign`). Consumes `BookingBooked`, `BookingCancelled`, and `BookingModified` from Kafka to supersede or withdraw pending invitations. |
| **Phase 3 (`PF-01`, `PF-47`)** | **`organisation-service`** | `organisation_db` (PostgreSQL) | `Organisation` and `Facility` aggregates (grouped together because every `Facility` belongs strictly to one `Organisation`), facility rate-card basics, blocked-carer lists, and facility-specific rule config (`PF-22`). | Publishes `Organisation*` and `Facility*` outbox events. *Phase 1–2 bridge:* `organisationId` and `facilityId` UUIDs on write records plus JWT tenancy claims enforce `#25` scoping before Phase 3 with zero rework. |
| **Phase 5 (`PF-20`–`PF-25`)** | **`compliance-service`** *(+ `shared-eligibility` lib)* | `compliance_db` (PostgreSQL) | Compliance evidence records (right to work, registration, DBS, training) and document expiry metadata (`PF-20`, `PF-21`). | Publishes `CarerComplianceUpdated` outbox events for projections and exposes authoritative shift-time compliance checks for assignment revalidation. |
| **Phase 6–7 (`PF-48`–`PF-50`, `PF-52`)** | **`directory-service`** | `directory_db` (PostgreSQL) | Opt-in shared professional directory listings, third-party verification records/provenance, hybrid trust policies, and Phase 7 cross-instance federation. | Hard DB isolation from `carer_db` guarantees organisation-private carer records never leak into shared or federated directory views. |
| **Phase 8 (`PF-26`–`PF-28`, `PF-55`)** | **`notification-service`** | `notification_db` (PostgreSQL) | User notification preferences, templates, and outbound push/SMS/email delivery state. | Pure asynchronous Kafka consumer of stable outbound events (`PF-26`); external provider latency or failures never block core staffing writes. |

---

### 2.3 User Authentication & Fast CI/CD Staged OIDC Strategy

1. **Vendor-neutral OIDC Resource Servers:** Every HTTP-exposed Sanitas microservice uses `spring-boot-starter-oauth2-resource-server` and depends **only** on standard OIDC discovery / JWKS (`OIDC_ISSUER_URI`) plus a flat, vendor-neutral **Sanitas JWT Claim Contract**:
   - `iss`, `sub` (immutable actor UUID), `aud`, `iat`, `exp`
   - `roles`: `["ORG_ADMIN" | "FACILITY_MANAGER" | "CARER" | "VERIFIER"]`
   - `org_id`: UUID of the user's organisation (when organisation-scoped)
   - `facility_ids`: array of authorised facility UUIDs (for `FACILITY_MANAGER`)
   - `carer_id`: UUID of the authenticated professional's `Carer` record (for `CARER`)
   - `scope`: OAuth2 scopes, including internal M2M scopes (`internal:orchestrate`, `internal:reconcile`, `internal:invitation-assign`, `internal:invitation-lock`)
2. **Container-free PR CI (`./gradlew build` stays ~45s):**
   - Pull-request CI **never** boots Keycloak or an external auth container.
   - Controller slice tests (`@WebMvcTest`) use `spring-security-test` `jwt()` mutators in memory.
   - Service integration tests (`@SpringBootTest`) validate real cryptographically signed JWTs against an in-JVM test JWK endpoint.
3. **Staged Runtime OIDC Issuer (Local Phase 1–2 Dev → Pre-Pilot Hardening Gate `#64`):**
   - **During local Phase 1 & Phase 2 development (`local` synthetic profile only):** A lightweight Spring Boot 4 OAuth2 Authorization Server (`dev-auth-server`, `127.0.0.1:8009`) serves synthetic dev users (`POST /dev/tokens`) and M2M `client_credentials` clients (`booking-orchestration-service`, `booking-orchestration-reconciler`, `invitation-service`) on `127.0.0.1` so daily local multi-service and Phase 2 Web UI (`#76`) runs do not require a ~500 MB Keycloak container. It is strictly gated to `local`/`test` synthetic profiles — no custom login UI, password reset, or MFA is built in Java.
   - **Pre-Pilot Hardening Gate (`#64`) & Production:** **Keycloak** (pinned Quarkus image with a versioned `--import-realm` JSON and OIDC Protocol Mappers emitting the exact flat claims above, or an external enterprise OIDC IdP) becomes the runtime issuer via `OIDC_ISSUER_URI` with **zero Java changes** in any resource server and zero real user-ID migration (as no real user data exists prior to the Pre-Pilot Gate).

---

### 2.4 Service-to-Service Authentication & Direct-Service Bypass Protection

1. **User-initiated orchestrated commands** (e.g., `booking-orchestration-service` → `booking-service` `/book` & `carer-service` `/availability/block`, and Phase 2 `invitation-service` → `booking-orchestration-service`):
   - Use **Dual-JWT authentication** over HTTPS/TLS (`127.0.0.1` HTTP in isolated local dev):
     - `Authorization: Bearer <user-jwt>` — the original caller's IdP-signed JWT is forwarded untouched.
     - `X-Service-Authorization: Bearer <m2m-jwt>` — an OAuth2 `client_credentials` JWT minted for the calling service (e.g., `client_id=booking-orchestration-service` with `scope=internal:orchestrate`, `client_id=invitation-service` with `scope=internal:invitation-assign` when forwarding a `ROLE_CARER` invitation acceptance to `booking-orchestration-service`, or `scope=internal:invitation-lock` when acquiring a shift lock in `booking-service` on a manager's behalf) and cached in memory via Spring Security's `OAuth2AuthorizedClientManager` (zero per-request IdP round-trip).
   - **Owning-service verification (`booking-service`, `carer-service`, `booking-orchestration-service`):**
     - Internal coordination endpoints (`/book`, `/pullout`, `/availability/block`, `/availability/unblock`) require **both** a valid `<m2m-jwt>` carrying `internal:orchestrate` **and** a valid `<user-jwt>` authorised for the target `org_id`/`facility_id`/`carer_id` (`#25`). In `booking-orchestration-service`, `POST /api/booking-orchestration/assign-carer` also blocks direct `ROLE_CARER` calls (`403 Forbidden`) unless accompanied by a valid `X-Service-Authorization` token carrying `internal:invitation-assign` and zero `roles`.
     - **Direct-service bypass blocked:** End users calling internal coordination endpoints directly without an `internal:orchestrate` M2M token receive `403 Forbidden`.
     - **Confused-deputy blocked & audit preserved (`#26`):** Because the owning service independently validates `<user-jwt>`, a bug in an upstream caller cannot cross organisation boundaries, and `user-jwt.sub` is recorded as the unspoofable audit actor on DB records and outbox events.
2. **System / background operations** (no active human session, e.g., durable saga reconciliation `#9`, orchestrator shift-request repair `#80`, or `invitation-service` lock release/backfill and scheduled expiry `PF-15`):
   - The initiating service authenticates using its cached OAuth2 `client_credentials` M2M JWT (`scope=internal:reconcile` for orchestrator repair/reconciliation, or `scope=internal:invitation-lock` for `invitation-service` lock releases and backfill, always with zero user `roles`) in `Authorization: Bearer <m2m-jwt>`, and the owning service records `SYSTEM:<client_id>` in the audit trail.
3. **Transport security:** Localhost (`127.0.0.1`) HTTP is permitted only inside isolated local synthetic development. Any multi-host, pilot, or externally reachable environment requires TLS (`#64`) and remains compatible with service-mesh mTLS in Phase 9 (`RM-32`).

---

## 3. Consequences

- **Unblocks Phase 1 Waves 1–7 without rework:** Flyway (`#15`), saga persistence (`#9`), baseline OIDC security (`#11`), ownership scoping (`#25`), actor audit (`#26`), and v1 outbox events (`#29`, `#53`, `#1`) now have fixed database, claim, and header contracts.
- **Unblocks Phase 2 (`PF-11` / `#37`):** Invitations have a clear home (`invitation-service` + `invitation_db`) and a single safe assignment integration point (`booking-orchestration-service`).
- **Fast developer & CI loop preserved:** PR CI remains container-free (~45s), local Phase 1 backend development stays lightweight, and Pilot/Phase 2 gets production-grade login/MFA via Keycloak without rewriting resource-server security.
- **Operational trade-off:** More services over Phases 2–8 mean more databases and outbox publishers to operate; this is mitigated by shared Gradle conventions in root `build.gradle.kts`, just-in-time module creation per phase, and standardized Flyway/outbox/OIDC patterns established in Phase 1.
