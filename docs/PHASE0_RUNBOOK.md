# Phase 0 Runbook: Local Synthetic End-to-End Slice

This runbook documents how to run, verify, and tear down the **Phase 0 local synthetic end-to-end slice** across all five Sanitas microservices, and records the prototype's mock eligibility rules and known concurrency, projection, and recovery limitations.

> **Operational boundary — local synthetic demonstration only:**
> Phase 0 exercises the existing 5-service CQRS and orchestration workflow on `127.0.0.1` using **synthetic data only**. It is **not** safe for real personal data, real staffing decisions, or external network access, and does **not** constitute evidence of Phase 1 pilot readiness.
>
> **Explicitly out of scope for Phase 0:** invitations (`PF-11`–`PF-15`, `PF-53`–`PF-55`), grouped bookings/shifts (`PF-02`), paginated shift feeds (`PF-07`/`PF-10`), authentication/authorization (`RM-14`), production container hardening (`RM-32`/`RM-35` Phase 9), and connected directories.

---

## 1. Prerequisites

- **JDK 25 LTS** (Eclipse Temurin 25 recommended; enforced via the Gradle 9.9.3 toolchain).
- **Docker** and **Docker Compose v2** (`docker compose` or `docker-compose`) for local infrastructure (not required for `./gradlew build`).
- **Python 3** (standard library only) for `scripts/check-stack-security.py` and `scripts/verify-phase0-e2e.py`.
- Network access on the first run to pull pinned container images, Gradle 9.9.3, and Maven dependencies.

---

## 2. Step-by-Step Local Setup & Verification

### 2.1 Check for Existing Local Services First

Never assume local ports or containers are disposable. Before starting the stack, confirm no unexpected services own the Phase 0 ports (`5432`, `5433`, `6379`, `8001`–`8005`, `9080`, `9081`, `9092`):

```bash
docker ps --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'
ss -tln | grep -E ':(5432|5433|6379|800[1-5]|908[01]|9092)\b' || true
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

Start the pinned Compose infrastructure (`apache/kafka:4.4.0` KRaft, `redis:8.12.1-alpine`, `postgres:18.7-alpine` ×2, Kafbat Kafka UI, and Redis Insight):

```bash
docker compose up -d --wait
docker compose ps
```

Then start `dev-auth-server` (local OIDC profile) and all five Spring Boot services (either via `./start.sh` or in separate terminals):

```bash
./gradlew :dev-auth-server:bootRun --args='--spring.profiles.active=local'
./gradlew :booking-service:bootRun
./gradlew :carer-service:bootRun
./gradlew :view-maintenance-service:bootRun
./gradlew :read-api-service:bootRun
./gradlew :booking-orchestration-service:bootRun
```

Wait until all `/actuator/health` endpoints report `{"status":"UP"}` on `127.0.0.1:8009` and `127.0.0.1:8001`–`8005` (and `GET http://127.0.0.1:8004/api/read/health` reports `{"status":"UP","redis":"UP"}`).

### 2.4 Verify Local Network Isolation

Confirm that every infrastructure and application port is bound strictly to loopback (`127.0.0.1`) rather than `0.0.0.0` or `::`:

```bash
ss -tln | grep -E ':(5432|5433|6379|800[1-5]|908[01]|9092)\b'
```

Expected: all 11 listening sockets show `127.0.0.1:<port>` (all five services default `server.address` to `${SERVER_ADDRESS:127.0.0.1}` and all `docker-compose.yml` ports are mapped to `127.0.0.1`).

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

## 4. Known Concurrency, Projection & Recovery Limitations

All items below remain intentionally deferred to **Phase 1 (Pilot Readiness & Safety Gate)** and later phases in [ROADMAP.md](../ROADMAP.md). Do not treat Phase 0 as evidence that these risks are mitigated:

### Write-Side & Assignment Concurrency
- **No optimistic locking (`RM-09` / `#7`):** Neither `Booking` nor `Carer` declares `@Version`; concurrent `bookCarer` calls can both pass the `OPEN` check and overwrite each other.
- **Availability overlap race & boundary mismatch (`RM-10` / `#8`):** `CarerService.blockAvailability` performs an unlocked check-then-insert with no database exclusion constraint. Its JPQL query uses inclusive `<=` / `>=` (treating back-to-back shifts as overlapping), whereas `BookingEventHandler` uses strict `isBefore`.
- **Direct-service bypass (`RM-14`, `RM-25`):** `booking-service` `/book` can be called directly without going through `booking-orchestration-service`, bypassing availability blocking, and `bookCarer` does not revalidate carer existence, status, or eligibility.

### Cross-Service Orchestration & Failure Recovery
- **Best-effort in-memory saga (`RM-11` / `#9`):** `BookingOrchestrationService.assignCarerToBooking` executes Phase 1 (`POST /book`) followed by Phase 2 (`PUT /availability/block`) over HTTP with no durable saga log or reconciliation job. A crash between phases leaves the shift `BOOKED` with no availability block; a failed Phase 2 rollback logs an error and throws `"Manual intervention required"`.
- **Client-supplied shift times (`RM-12` / `#26`):** `AssignCarerRequest` passes `startTime` and `endTime` from the caller instead of loading authoritative shift times from `booking-service`.
- **No command idempotency (`RM-13` / `#10`):** Write endpoints lack idempotency keys; Resilience4j retries are held at `maxAttempts: 1` until `RM-13` adds idempotent retry and 4xx/5xx classification.

### Events & Advisory Read Projections
- **Dual write without outbox (`RM-01` / `#1`):** `BookingService` and `CarerService` call `repository.save(...)` and `kafkaTemplate.send(...)` in the same `@Transactional` method without checking the send future. A Kafka failure or crash leaves PostgreSQL and Redis permanently out of sync.
- **No idempotency, ordering, or DLQ (`RM-05`, `RM-20`):** Event handlers do not deduplicate by `eventId`, silently drop out-of-order `BookingModified` / `BookingBooked` / `CarerUpdated` events when prerequisite keys are missing, and lack a `DefaultErrorHandler` / dead-letter topic. **Do not assume Kafka replay is safe for recovery.**
- **Lost updates, stale rebuilds, and broken pullout restore (`RM-02`, `RM-04`, `RM-06`, `RM-07`):**
  - Whole-list JSON blobs in Redis are mutated via unlocked read-modify-write (`RM-04`) using blocking `KEYS` scans (`RM-22`).
  - Non-significant updates (except `hourlyRate`) are not persisted to cached projection data (`RM-02`).
  - Re-evaluating a modified booking or carer treats shifts as open and can reopen already-booked shifts (`RM-06`).
  - `restoreCarerEligibilityAfterPullout` checks `anyMatch(c -> true)` to guess if another booking is open (`RM-07`).
- **24-hour Redis TTL (`RM-08`):** `CarerData:*`, `BookingData:*`, `AvailableShiftsPerCarer:*`, and `EligibleCarersPerShift:*` expire after 24 hours with no refresh or rebuild pipeline.
- **Projection staleness & lag (`RM-23` / `#36`):** Read API list endpoints now return bounded `PageResponse<T>` pages, distinguish missing projections (`404 Not Found`) from known entities with zero matches (`200 OK` empty page), and probe Redis via `PING` on `/api/read/health` (`200`/`503`). Projection freshness timestamps (`projectionAsOf`) and consumer lag metrics remain deferred to the Pre-Pilot Gate / Phase 8. Always treat read responses as advisory and revalidate on write services.

### Security & Privacy (`RM-14`–`RM-19`)
- **No auth/authz (`RM-14`):** All HTTP endpoints are unauthenticated inside the Phase 0 `127.0.0.1` boundary; `bookedBy` / `cancelledBy` / `pulloutBy` are caller-supplied strings.
- **Personal data in events and Redis (`RM-15`, `RM-30`):** Direct contact PII (`email`, `phone`) and raw `visaStatus` have been stripped from Kafka events and Redis projections (`#53`/`#61`, replaced by derived `WorkAuthorization`), while `firstName`/`lastName` remain in org-scoped candidate projections and formal GDPR retention schedules/at-rest encryption remain for the Pre-Pilot Gate. Application logs omit raw event payloads, downstream response bodies, and personal fields, default to `INFO`, and propagate `X-Correlation-Id` into SLF4J `MDC`, while distributed tracing and structured JSON log output remain deferred. Use **synthetic records only** until Phase 1 privacy controls are complete.

---

## 5. Related Documentation

- [README.md](../README.md) — Architecture overview, module ports, and API quick start.
- [docs/STACK_UPGRADE_REVIEW.md](STACK_UPGRADE_REVIEW.md) — Phase 0 dependency inventory, OSV/Trivy audit results, compatibility, and rollback procedures (`#93` / PR `#94`).
- [ROADMAP.md](../ROADMAP.md) — Full product roadmap (`PF-xx`), technical foundations (`RM-xx`), and Phase 1 pilot readiness gate.
