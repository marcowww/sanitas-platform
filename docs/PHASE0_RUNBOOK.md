# Phase 0 Runbook: Local Synthetic End-to-End Slice

This runbook documents how to run, verify, and tear down the **Phase 0 local synthetic end-to-end slice** across all five Sanitas microservices, and records the prototype's mock eligibility rules and known concurrency, projection, and recovery limitations.

> **Operational boundary — local synthetic demonstration only:**
> Phase 0 exercises the existing 5-service CQRS and orchestration workflow on `127.0.0.1` using **synthetic data only**. It is **not** safe for real personal data, real staffing decisions, or external network access, and does **not** constitute evidence of Phase 1 pilot readiness.
>
> **Explicitly out of scope for Phase 0:** invitations (`PF-11`–`PF-15`, `PF-53`–`PF-55`), grouped bookings/shifts (`PF-02`), paginated shift feeds (`PF-07`/`PF-10`), authentication/authorization (`RM-14`), production container hardening (`RM-32`/`RM-35` Phase 9), and connected directories.

---

## 1. Prerequisites

- **JDK 25 LTS** (Eclipse Temurin 25 recommended; enforced via the Gradle 9.9.4 toolchain).
- **Docker** and **Docker Compose v2** (`docker compose` or `docker-compose`) for local infrastructure (not required for `./gradlew build`).
- **Python 3** (standard library only) for `scripts/check-stack-security.py` and `scripts/verify-phase0-e2e.py`.
- Network access on the first run to pull pinned container images, Gradle 9.9.4, and Maven dependencies.

---

## 2. Step-by-Step Local Setup & Verification

### 2.1 Check for Existing Local Services First

Never assume local ports or containers are disposable. Before starting the stack, confirm no unexpected services own the local stack ports (`5432`–`5434`, `6379`, `8001`–`8006`, `8009`, `9080`, `9081`, `9092`):

```bash
docker ps --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'
ss -tln | grep -E ':(543[2-4]|6379|800[1-69]|908[01]|9092)\b' || true
```

### 2.2 Run Automated Build & Stack Security Checks

```bash
# Clean build and all 6-module unit/integration tests on Java 25 LTS
./gradlew clean build --no-daemon --max-workers=2

# Verify stack security checker self-tests
python3 -m unittest scripts/test_check_stack_security.py

# Verify wrapper SHA-256 checksums, pinned Compose digests, 127.0.0.1 bindings, and 0 Maven OSV advisories
python3 scripts/check-stack-security.py --osv
```

### 2.3 Start Localhost-Only Infrastructure & Services

Start the pinned Compose infrastructure (`apache/kafka:4.4.0` KRaft, `redis:8.12.2-alpine`, `postgres:18.7-alpine` ×3, Kafbat Kafka UI, and Redis Insight):

```bash
docker compose up -d --wait
docker compose ps
```

Then start `dev-auth-server` (local OIDC profile) and all six Spring Boot services (either via `./start.sh` or in separate terminals):

```bash
./gradlew :dev-auth-server:bootRun --args='--spring.profiles.active=local'
./gradlew :booking-service:bootRun
./gradlew :carer-service:bootRun
./gradlew :view-maintenance-service:bootRun
./gradlew :read-api-service:bootRun
./gradlew :booking-orchestration-service:bootRun
./gradlew :invitation-service:bootRun
```

Wait until all `/actuator/health` endpoints report `{"status":"UP"}` on `127.0.0.1:8009` and `127.0.0.1:8001`–`8006` (and `GET http://127.0.0.1:8004/api/read/health` reports `{"status":"UP","redis":"UP"}`).

### 2.4 Verify Local Network Isolation

Confirm that every infrastructure and application port is bound strictly to loopback (`127.0.0.1`) rather than `0.0.0.0` or `::`:

```bash
ss -tln | grep -E ':(543[2-4]|6379|800[1-69]|908[01]|9092)\b'
```

Expected: all listening sockets show `127.0.0.1:<port>` (all services default `server.address` to `${SERVER_ADDRESS:127.0.0.1}` and all `docker-compose.yml` ports are mapped to `127.0.0.1`).

### 2.5 Run the Repeatable Synthetic End-to-End Check & Synthetic Generator

```bash
# Minimal auth-aware E2E check
python3 scripts/verify-phase0-e2e.py --poll-timeout-seconds 30

# Full deterministic multi-scenario synthetic dataset + projection verification (#114)
python3 scripts/generate-synthetic-data.py --seed 42 --verify --yes
```

What `scripts/verify-phase0-e2e.py` proves end to end (fail-closed, localhost-only, no proxies/redirects, synthetic data only):

1. **Service health & OIDC auth:** Verifies `/actuator/health` returns `UP` for `dev-auth-server` (`8009`) and all 5 services (`8001`–`8005`), checks real Redis connectivity via `/api/read/health`, mints a scoped synthetic `ORG_ADMIN` JWT from `dev-auth-server`, and confirms unknown projections return `HTTP 404`.
2. **Write-side creation:** Creates one eligible `RN` carer and one `HCA` carer via `carer-service` (`POST /api/carers`, with London WGS84 coordinates and Ofcom drama phone numbers), plus one `RN` shift and one matching `HCA` control shift via `booking-service` (`POST /api/bookings`).
3. **Positive Kafka → Redis projection convergence & mutual exclusion:** Polls paginated `read-api-service` endpoints (`PageResponse<T>`) with a bounded timeout across all four endpoints (`/api/read/shift/{rn|hca}/eligible-carers` and `/api/read/carer/{rn|hca}/eligible-shifts`), requiring **positive convergence proof for both carers** (the `HCA` carer must appear on the `HCA` control shift before its absence from the `RN` shift is accepted as exclusion).
4. **Orchestrated assignment & authoritative verification:** Assigns the eligible `RN` carer through `booking-orchestration-service` (`POST /api/booking-orchestration/assign-carer`, with `Idempotency-Key`), then independently verifies:
   - `booking-service` authoritative state is `status=BOOKED` with `assignedCarerId` set to the `RN` carer,
   - `carer-service` created the authoritative availability block for that booking, and
   - `read-api-service` converges to show `status=BOOKED` in the carer's projection.
5. **Conflicting / failed assignment path:** Attempts to assign the second (`HCA`) carer to the already-booked `RN` shift through `booking-orchestration-service`, requires confirmed `HTTP 409 Conflict` RFC 9457 `ProblemDetail` (`status=409`, `detail`), and verifies the authoritative booking remains assigned to the original `RN` carer with zero availability blocks created for the rejected carer.

### 2.6 Safe Teardown

Stop the five local Spring Boot processes and stop only the containers started for this run:

```bash
./stop.sh
docker compose down
```

> **Destructive-reset warning:** Do **not** run `docker compose down -v` or `scripts/cleanup-datastores.sh` (`DROP SCHEMA public CASCADE` / `FLUSHALL`) unless you have verified the containers and volumes belong exclusively to a disposable local synthetic test run.

---

## 3. Phase 1 Eligibility Rules (`RM-26` / `#54` & `D-17`)

Phase 1 replaced all `hashCode()` and `Math.random()` mocks in `EligibilityRulesEngine` with deterministic **D-17** evaluation (`evaluate(CarerProjection, CarerScheduleSummary, BookingProjection)`). Remaining Phase 3/5 gaps before real-world legal reliance:

| Rule | Phase 1 Implementation | Remaining Phase 3/5 Scope |
|---|---|---|
| **Grade** | Exact case-sensitive `String.equals` on non-blank `grade`. | Controlled vocabulary (`PF-05`). |
| **Qualifications** | `carer.qualifications.containsAll(booking.requiredQualifications)`. | Compliance evidence & shift-time document expiry (`PF-20`, `PF-21`). |
| **Distance & Catchment** | Bird's-flight WGS84 Haversine in **statute miles** (`distanceMiles`) using optional `latitude`/`longitude` (or `0.0` for matching labels; `DISTANCE_UNAVAILABLE` soft exclusion when coordinates absent). Hard platform catchment `PLATFORM_CATCHMENT_RADIUS_MILES` (default `50` miles); carer-narrowed `maxTravelDistance` is a soft preference. | Real address/postcode geocoding & PostGIS spatial queries (`PF-01`, `PF-25`). |
| **Work Authorization** | Derived `WorkAuthorization` tier (`UNRESTRICTED`/`RESTRICTED` pass; `NONE`/missing fail closed; zero `facilityId.hashCode()` mocks). | Facility-specific sponsorship rules & UK Student visa weekly hour limits (`PF-22`, `PF-51`). |
| **Availability & Status** | Enforces `OPEN` shift, `ACTIVE` carer, and half-open `[startTime, endTime)` booked-shift overlap checks. | Carer-declared soft unavailability (`PF-23`) and WTR rest limits (`PF-24`). |

---

## 4. Known Remaining Pre-Pilot Limitations (Milestone #22 & Later Phases)

Phase 1 (Milestone `#13`) resolved optimistic locking (`RM-09`), half-open availability overlap exclusion (`RM-10`), authoritative orchestrator shift times (`RM-12`), idempotency & 4xx/5xx retry classification (`RM-13`), OIDC/Dual-JWT auth & tenancy scoping (`RM-14`, `PF-33`, `PF-34`), PII-minimised v1 events with coarse carer coordinates & erasure (`RM-15`, `RM-21`, `PF-35`), per-entry Redis Hashes & Index Sets with serialized in-instance listeners (`RM-02`, `RM-04`, `RM-06`, `RM-07`, `RM-08` TTL removal), real D-17 eligibility rules (`RM-26`), and Read API pagination / `404` vs `200 []` / past-open filtering / Redis `PING` health (`RM-23` dev slice).

The following items remain intentionally deferred to **Milestone #22 (Pre-Pilot Hardening Gate)** and Phases 2–9 in [ROADMAP.md](../ROADMAP.md). Do not expose the platform to real users or external networks until the Pre-Pilot Gate is cleared:

### Write-Side Revalidation & Saga Recovery
- **Write-side compliance revalidation (`PF-20`, `PF-21`, `#47`, `#48`):** Booking assignment (`booking-orchestration-service`) and invitation creation (`invitation-service`) now enforce D-17 hard eligibility (`organisationId`, `OPEN` shift, `ACTIVE` carer, exact clinical grade, mandatory qualifications, derived `WorkAuthorization`, 50-mile platform catchment, and non-overlapping booked availability) authoritatively against live write-service state; Phase 5 compliance evidence, shift-time document expiry, facility blocklists, and UK Student visa/WTR caps remain in `#47`/`#48`.
- **Direct cancellation vs. orchestrated cancellation (`#9`):** Use `POST /api/booking-orchestration/cancel-booking` (`ORG_ADMIN` / `FACILITY_MANAGER`) to cancel a `BOOKED` shift and automatically release the carer's availability block via `internal:reconcile`. Calling `POST /api/bookings/{id}/cancel` directly still leaves the block in `carer_db` until you send the same booking to `cancel-booking`, which releases the block of an already cancelled shift. Automatic recovery lands in `#9`.
- **Best-effort in-memory saga (`RM-11` / `#9`):** Orchestration has no durable `orchestration_db` saga log or crash-recovery reconciliation job yet; uncertain cleanup outcomes surface explicitly as HTTP `500` with `outcome=UNKNOWN`.

### Events & Advisory Read Projections
- **Dual write without outbox (`RM-01` / `#1`):** `BookingService`, `CarerService`, and `InvitationService` publish to Kafka after `saveAndFlush(...)` without a transactional outbox relay.
- **No distributed deduplication, ordering, or DLQ (`RM-05` / `#4`, `RM-20` / `#14`):** Event handlers lack distributed `eventId` deduplication, out-of-order buffering, and a Kafka Dead-Letter Topic (`DefaultErrorHandler` / `ErrorHandlingDeserializer`). Multi-instance horizontal scaling of `view-maintenance-service` also requires distributed Redis coordination beyond the single-instance `ProjectionMutationLock`.
- **Automated projection rebuild & staleness signals (`RM-08` / `#6`, `RM-23`, `RM-31`):** Source projections no longer expire after 24 hours, and `ReadProjectionService` returns `404` for missing projections and hides past `OPEN` shifts, but automated rebuild from PostgreSQL after Redis loss, `projectionAsOf` timestamps, and consumer lag metrics remain deferred.

### Infrastructure Security, Privacy & Operations (`RM-16`, `RM-19`, `RM-30`, `RM-33`)
- **Local infrastructure credentials & Keycloak cutover (`#12`, `#64`, `#66`):** Local Compose services (`Kafka`, `Redis`, `PostgreSQL`) and `dev-auth-server` remain strictly loopback-only (`127.0.0.1`). Pilot/production profiles, Redis/Kafka auth, TLS, rate limiting, CORS, and Keycloak cutover live in Milestone `#22`.
- **Privacy & observability remainders (`#53`, `#61`, `#56`):** Direct contact PII (`email`, `phone`) and raw `visaStatus` are excluded from Kafka and Redis, and carer coordinates are rounded to 2 decimal places (`~0.5` mi) in events/projections while exact coordinates stay in `carer_db`; formal GDPR retention schedules, DB encryption at rest, OpenTelemetry tracing, and structured JSON logs remain in Milestone `#22`. Use **synthetic records only** until the Pre-Pilot Gate is complete.

---

## 5. Related Documentation

- [README.md](../README.md) — Architecture overview, module ports, and API quick start.
- [docs/STACK_UPGRADE_REVIEW.md](STACK_UPGRADE_REVIEW.md) — Phase 0 dependency inventory, OSV/Trivy audit results, compatibility, and rollback procedures (`#93` / PR `#94`).
- [ROADMAP.md](../ROADMAP.md) — Full product roadmap (`PF-xx`), technical foundations (`RM-xx`), and Phase 1 pilot readiness gate.
