# Sanitas Platform

An open-source healthcare staffing platform using **Command Query Responsibility Segregation (CQRS)** and event-driven microservices, built with **Java 25 LTS**, **Spring Boot 4.2**, **Apache Kafka 4 (KRaft)**, **Redis 8**, and **PostgreSQL 18**.

## 🎯 Mission

**Sanitas** is open-source, provider-led healthcare staffing software built to help care providers connect open shifts directly with qualified, available healthcare professionals — with the aim of widening access to care and reducing staffing friction and agency overhead.

Providers publish shifts, discover eligible professionals, and fill shifts through invitations (including targeted outreach to preferred carers), applications, or permitted direct claims, while recording published rates and confirmed worked hours. Professionals manage their availability and directory visibility, review opportunities, and track assignments through reusable APIs and open-source web interfaces.

Sanitas is designed around an internationally reusable core (addressing UK healthcare rules first) that supports a single organisation running its own instance, multiple organisations sharing an instance with strict tenancy isolation, and — eventually — independent instances opting in to connect their professional directories and share third-party verification records. Patient records, clinical decisions, invoicing, payroll, and payments sit intentionally outside the product boundary. See [ROADMAP.md](ROADMAP.md) for the full product roadmap and phase plan.

## 🏗️ Architecture Overview

CQRS separates the model used to change data from the models used to answer questions:

- **Write models** hold authoritative booking and carer records in their respective PostgreSQL databases. Write services handle commands such as changing qualifications or assigning a booking.
- **Read models** are derived projections in Redis, shaped around queries: "Which shifts is this carer eligible for?" and "Which carers are eligible for this booking?" They are not the authoritative records.
- **Events** describe changes to the write models. The view-maintenance service consumes those events and updates the projections; the read API serves queries from Redis.

```mermaid
flowchart LR
  Commands[Commands] --> Writes[Booking and carer write services]
  Writes --> DB[(Authoritative write models)]
  Writes -->|Domain events| Kafka[Kafka]
  Kafka --> Maintenance[View maintenance]
  Maintenance --> Redis[(Derived read projections)]
  Queries[Queries] --> ReadAPI[Read API]
  ReadAPI --> Redis
```

### Why different models?

Eligibility is a relationship between a carer and a booking, not a field owned by either record alone. Computing it for every query would require combining and evaluating data from both sides. Instead, the design moves that work to the change-processing path and stores the result under the carer's ID. The goal is an expected **O(1) key lookup** to locate a carer's precomputed eligible-shifts projection, independent of the total number of carers and bookings. The reverse projection provides the same direct lookup by booking ID.

This does not make the entire API response O(1): retrieving, deserializing and returning a list depends on its size. The current implementation stores each list as JSON, and checking whether a particular carer is eligible for a particular shift scans that list. The trade-off is more work maintaining projections when relevant data changes, in exchange for avoiding eligibility recalculation on every read.

The relationship can change even when the booking itself does not. A carer moving house can change which locations are within travel distance; gaining or losing a qualification can change which shifts they match; accepting a booking can make them unavailable for overlapping shifts. Those changes can affect both the carer's list of eligible shifts and the eligible-carer lists for multiple bookings.

The reverse is also true. A booking's requirements, location or time can change, affecting the set of carers who match it and each affected carer's list of shifts. For example, a shift might require a children's services qualification, or a patient's circumstances might introduce a preference for a woman carer where applicable. These are examples of changing requirements, not fixed rules that define the architecture.

The intended design is to recalculate or adjust affected projections whenever relevant facts change, in either direction. A change to one record can therefore update many read views. Processing is asynchronous: a successful write can be visible in the write model before its effects appear in the read API. Queries may temporarily return stale results, so an authoritative command must still enforce its own invariants.

### Target Complete Architecture

Building on the current five-service core, the complete platform follows a **phased, domain-aligned multi-service architecture** with strict database-per-service isolation, transactional-outbox Kafka events, and advisory CQRS read projections ([ADR 0001](docs/adr/0001-service-boundaries-and-auth.md), [ROADMAP.md](ROADMAP.md)). Building on the hardened core (`booking-service` evolving into grouped bookings and shifts, `carer-service` for organisation-private records and availability, `booking-orchestration-service` for durable, concurrency-safe cross-service assignment sagas, `view-maintenance-service`, and `read-api-service`), the full architecture adds dedicated services as each roadmap phase lands: **`invitation-service`** for targeted shift outreach and expiry, **`organisation-service`** for organisations and facilities, **`compliance-service`** paired with a shared deterministic eligibility rule library (so advisory feeds and write-side revalidation run identical rules), **`directory-service`** keeping opt-in shared listings, verifications, and cross-instance federation physically isolated from organisation-private carer databases, and **`notification-service`** for asynchronous push/SMS/email alerts. Every HTTP service enforces tenancy and role boundaries as a standard **OIDC JWT** resource server (backed by Keycloak or an external identity provider for pilot and production) with **Dual-JWT service-to-service authorization** preventing direct-service bypass, served to users through open-source provider and professional web interfaces. *(Services beyond the current five modules represent the decided target architecture and are not yet implemented.)*

```mermaid
flowchart TB
  Clients["Provider and Professional Web UI / API Clients"]
  IdP["OIDC Identity Provider (Keycloak or External OIDC)"]

  Clients -->|OIDC Login and JWT| IdP
  Clients -->|User JWT Commands| Orch
  Clients -->|User JWT Commands| Inv
  Clients -->|User JWT Queries| ReadAPI

  subgraph Core["Core Write and Orchestration Services (PostgreSQL per Service)"]
    Orch["booking-orchestration-service (orchestration_db)"]
    Booking["booking-service (booking_db)"]
    Carer["carer-service (carer_db, org-private)"]
  end

  subgraph Planned["Phased Domain Services (PostgreSQL per Service)"]
    Inv["invitation-service (Phase 2, invitation_db)"]
    Org["organisation-service (Phase 3, organisation_db)"]
    Comp["compliance-service (Phase 5, compliance_db)"]
    Dir["directory-service (Phase 6-7, directory_db, isolated)"]
  end

  Inv -->|Dual-JWT Accept| Orch
  Orch -->|Dual-JWT Book or Pullout| Booking
  Orch -->|Dual-JWT Block or Unblock| Carer
  Orch -.->|Shift-Time Compliance Check| Comp

  Kafka["Apache Kafka 4 KRaft (Versioned Outbox Events)"]
  Booking -->|Outbox Events| Kafka
  Carer -->|Outbox Events| Kafka
  Inv -->|Outbox Events| Kafka
  Org -->|Outbox Events| Kafka
  Comp -->|Outbox Events| Kafka
  Dir -->|Outbox Events| Kafka
  Kafka -.->|Supersede Competing Invites| Inv

  subgraph ReadAndAsync["CQRS Advisory Read Side and Async Consumers"]
    ViewMaint["view-maintenance-service"]
    Redis[("Redis 8 Advisory Projections")]
    ReadAPI["read-api-service"]
    Notify["notification-service (Phase 8, notification_db)"]
  end

  Kafka --> ViewMaint
  ViewMaint --> Redis
  ReadAPI --> Redis
  Kafka --> Notify
```

### Current Implementation Status (Phase 2 In Progress — Pre-Pilot)

Sanitas has completed the **Phase 1 local core** (Milestone `#13` closed) and is actively implementing **Phase 2 (usable provider and professional flow)**; it is **not yet ready for real-user pilot or production staffing decisions**:

- **Implemented in the current core:** Flyway-managed PostgreSQL schemas (`V1`–`V9` in `booking-service`, `V1`–`V9` in `carer-service`, plus `V1`–`V5` in `invitation-service`) with `ddl-auto: validate`, UTC `Instant` (`TIMESTAMPTZ` / `tstzrange`) shift and availability times (`#29`), immutable response DTOs and bounded pagination (`PageResponse<T>`), typed update DTOs with Bean Validation, RFC 9457 `ProblemDetail` errors (with `401`/`403` and optional machine-readable `reasonCode` including `SHIFT_NOT_OPEN`, `CARER_NOT_ELIGIBLE`, `CARER_UNAVAILABLE_OVERLAP`, `INVITATION_EXPIRED`, `INVITATION_NOT_PENDING`, and `TIMESHEET_ALREADY_SUBMITTED`), `X-Correlation-Id` propagation and log PII scrubbing, booking and carer state machines (`OPEN → BOOKED → COMPLETED / CANCELLED`, `CarerStatus`, `OPEN`-only edits including shift times), worked-hours submission and facility confirmation with a pullout/cancel lock (`#57`), `@Version` optimistic locking, per-carer row locking + PostgreSQL `EXCLUDE USING gist` half-open `[start, end)` availability enforcement, authoritative shift-time loading, durable `Idempotency-Key` + tokenized system-credential (`internal:reconcile`) rollback compensation, classified 4xx/5xx Resilience4j retries & circuit breakers, vendor-neutral **OIDC JWT Resource Server** auth + **Dual-JWT service-to-service enforcement** (`#11`), strict **`org_id`/`facility_ids`/`carer_id` tenancy & ownership scoping** across write, read, orchestration, invitation, and eligibility services (`#25`), **unspoofable JWT-derived audit actors** (`jwt.sub` / `SYSTEM:<client_id>`) persisted on entities and emitted on booking/carer/invitation domain events (`#26`), **v1 versioned Kafka event envelopes** (published for booking, carer, and all 6 invitation lifecycle events), **complete single-shift invitation lifecycle** (`#37`–`#41`, `#43`: create, inbox/shift reads, Dual-JWT `internal:invitation-assign` accept & decline, withdraw, scheduled expiry, and `booking-events` superseding/withdrawal), a **local web UI for facility managers and carers** (`#76`, see [web/README.md](web/README.md)), **orchestrated cancellation that releases the availability block** and blocking of direct `CARER` self-assignment, **PII-minimised events/projections + `CarerDeleted` erasure** (`#61`/`#53`), **concurrency-safe Redis Hash/Set projections** without silent 24h expiry or `KEYS *` scans (`#18`, `#6`, `#2`, `#44`, `#5`), pure deterministic **D-17** `HardEligibilityEvaluator` in `shared` with UK-first statute-mile distance & `50`-mile platform catchment (`#54`), Read API bounded pagination / `404` vs `200` empty state / real Redis health check (`#36`), and the auth-aware synthetic data generator (`scripts/generate-synthetic-data.py`, `#114`), backed by the `local`-only loopback-guarded `dev-auth-server` (`127.0.0.1:8009`).
- **In progress / pre-pilot gate:** Keycloak cutover + TLS (`#64`), atomic transactional outbox (`#1`), durable saga state (`#9`), Kafka DLQ (`#14`), event dedup (`#4`), automated Redis rebuild (`#6`), and production infrastructure/retention hardening live in the Pre-Pilot Hardening Gate (Milestone `#22`). See [ROADMAP.md](ROADMAP.md) for item-by-item status.

## 📦 Modules

### 1. **shared** (Common Module)
- Common DTOs (`PageResponse<T>`, `EligibleShiftDto`, `EligibleCarerDto`), RFC 9457 `ProblemDetail` error handling, `X-Correlation-Id` logging/propagation, and strict numeric utilities
- Booking events (v1): `BookingCreated`, `BookingModified` (typed `BookingChanges`), `BookingCancelled`, `BookingBooked`, `BookingPullout`, `BookingCompleted`, `BookingOpenToCarersChanged` (sent by `booking-service` when a waiting carer or an invitation closes a shift to other carers, `#80`)
- Carer events (v1, PII-minimised): `NewCarer`, `CarerUpdated` (typed `CarerChanges`), `CarerDeleted` (erasure)
- Invitation events (v1): `InvitationCreated`, `InvitationAccepted`, `InvitationDeclined`, `InvitationExpired`, `InvitationWithdrawn`, `InvitationSuperseded`
- Pure deterministic D-17 evaluator (`HardEligibilityEvaluator`) and shared `ConflictReasonCodes`

### 2. **booking-service** (Write Side)
- **Port:** 8001
- **Database:** PostgreSQL (port 5432)
- **Purpose:** Manage booking lifecycle and state transitions (`OPEN → BOOKED → COMPLETED / CANCELLED`, with `HELD` while a carer waits for an answer) with optimistic locking; decide who gets a shift when carers ask for it (`#80`, switched off by default)
- **APIs:**
  - `POST /api/bookings` - Create booking
  - `GET /api/bookings` - List bookings (paginated `PageResponse<BookingResponse>`)
  - `GET /api/bookings/{id}` - Get booking details
  - `PUT /api/bookings/{id}` - Update booking (`OPEN` or `HELD`; includes shift times)
  - `POST /api/bookings/{id}/cancel` - Cancel booking (`OPEN`, `HELD` or `BOOKED`)
  - `POST /api/bookings/{id}/book` - Assign carer (`OPEN` only)
  - `POST /api/bookings/{id}/pullout` - Remove assigned carer (`BOOKED → OPEN`)
  - `POST /api/bookings/{id}/worked-hours` - Submit worked hours (assigned carer or manager)
  - `POST /api/bookings/{id}/complete` - Confirm worked hours and complete (`BOOKED → COMPLETED`)
  - `GET /api/shift-requests`, `/{id}`, `/options` - Read requests to take a shift; the `POST` steps are for the orchestrator only (see [API_SUMMARY.md](API_SUMMARY.md))
  - `PUT /api/invitation-locks/{id}`, `POST /api/invitation-locks/{id}/release` - Keep invitations and requests apart (`invitation-service` only)
  - `GET /api/shift-settings`, `PUT /api/shift-settings` - How carers can take shifts, per organisation and care home

### 3. **carer-service** (Write Side)
- **Port:** 8002
- **Database:** PostgreSQL (port 5433)
- **Purpose:** Manage carer profiles, status (`ACTIVE`, `INACTIVE`, `SUSPENDED`), and concurrency-safe availability blocks
- **APIs:**
  - `POST /api/carers` - Create carer
  - `GET /api/carers` - List carers (paginated `PageResponse<CarerResponse>`)
  - `GET /api/carers/{id}` - Get carer details
  - `PUT /api/carers/{id}` - Update carer profile and/or status
  - `PUT /api/carers/{id}/status` - Update carer status
  - `DELETE /api/carers/{id}` - Delete carer and availability blocks (`ORG_ADMIN` only; emits `CarerDeleted` to purge Redis projections)
  - `PUT /api/carers/{id}/availability/block` - Block availability (`ACTIVE` carers only; half-open `[start, end)`)
  - `PUT /api/carers/{id}/availability/unblock` - Unblock availability
  - `PUT /api/carers/availability/release` - Release every block held for a booking (`internal:reconcile` only)

### 4. **view-maintenance-service** (Event Processor)
- **Port:** 8003
- **Storage:** Redis
- **Purpose:** Process events and maintain projections
- **Projections (Redis Hashes & Index Sets — no silent TTL):**
  - `AvailableShiftsPerCarer:{carerId}` - Redis Hash (`bookingId -> EligibleShiftDto` JSON; hides open shifts marked `openToCarers=false`)
  - `EligibleCarersPerShift:{bookingId}` - Redis Hash (`carerId -> EligibleCarerDto` JSON; keeps eligible carers visible to managers even while `openToCarers=false`)
  - `Index:Carers` / `Index:Bookings` - Redis Sets of active entity IDs (replaces blocking `KEYS *`)
- **Rules Engine:** Applies prototype eligibility rules

### 5. **read-api-service** (Read Side)
- **Port:** 8004
- **Storage:** Redis (read-only)
- **Purpose:** Fast read operations
- **APIs:**
  - `GET /api/read/carer/{id}/eligible-shifts` - Get eligible shifts for carer
  - `GET /api/read/shift/{id}/eligible-carers` - Get eligible carers for shift
  - Filtering and sorting capabilities

### 6. **booking-orchestration-service** (Orchestration Layer)
- **Port:** 8005
- **Purpose:** Coordinate complex booking operations across services
- **Pattern:** Synchronous orchestration with compensation-based rollback
- **APIs:**
  - `POST /api/booking-orchestration/assign-carer` - Assign carer to booking with two-phase operation (not callable by a `CARER` directly)
  - `POST /api/booking-orchestration/cancel-booking` - Cancel a booking and release its availability block
  - `POST /api/booking-orchestration/remove-carer` - Remove carer from booking with rollback
  - `POST /api/booking-orchestration/shift-requests` - Take a shift (direct claim, hold, or apply; `CARER` only)
  - `POST /api/booking-orchestration/shift-requests/{id}/withdraw` - Withdraw a waiting shift request (`CARER` only)
  - `POST /api/booking-orchestration/shift-requests/{id}/accept` - Accept a waiting shift request (`ORG_ADMIN` / `FACILITY_MANAGER`)
  - `POST /api/booking-orchestration/shift-requests/{id}/decline` - Decline a waiting shift request (`ORG_ADMIN` / `FACILITY_MANAGER`)
- **Features:**
  - Circuit breakers for service resilience
  - Attempted compensation on failure and scheduled repair job for unfinished shift requests (using tokenized `X-Assignment-Token` block/unblock)
  - Carer availability blocking
  - End-to-end booking coordination
  - Dual-JWT forwarding (caller `Authorization` JWT + cached OAuth2 `client_credentials` `X-Service-Authorization` M2M JWT)

### 7. **invitation-service** (Write Side — Phase 2)
- **Port:** 127.0.0.1:8006
- **Database:** PostgreSQL (`invitation_db`, port `127.0.0.1:5434`)
- **Purpose:** Manage shift invitation lifecycle (`PREPARING → PENDING → ACCEPTED`, `DECLINED`, `EXPIRED`, `WITHDRAWN`, `SUPERSEDED`), targeted preferred-carer outreach (`PF-53`), idempotent command handling, shift invitation locks (`internal:invitation-lock` on `booking-service`, `#80`), and Dual-JWT (`internal:invitation-assign`) assignment delegation to `booking-orchestration-service`
- **APIs:**
  - `POST /api/invitations` - Invite a carer to an open or held shift (`Idempotency-Key` and optional `declineWaiting` supported; acquires a `booking-service` lock before promoting to `PENDING`)
  - `GET /api/invitations/{id}`, `GET /api/invitations/carer/{carerId}`, `GET /api/invitations/shift/{bookingId}` - Read invitations (see [API_SUMMARY.md](API_SUMMARY.md))
  - `POST /api/invitations/{id}/respond` - Carer `ACCEPT` (Dual-JWT `internal:invitation-assign` orchestration + competing-invite superseding) or `DECLINE` (`Idempotency-Key` supported)
  - `POST /api/invitations/{id}/withdraw` - Facility/admin withdrawal (`Idempotency-Key` supported)
- **Background lifecycle:** Scheduled expiry job (`EXPIRED`), lock maintenance job (stuck-`PREPARING` cleanup, lock-release retries, and lock backfill for pre-existing `PENDING` invitations), and Kafka `booking-events` consumer (`BookingBooked` → `SUPERSEDED`, `BookingCancelled` / material `BookingModified` → `WITHDRAWN`)

### 8. **dev-auth-server** (`local` Profile Only — Synthetic Dev IdP)
- **Port:** 127.0.0.1:8009
- **Purpose:** Lightweight Spring Security 7 OAuth2 Authorization Server issuing ephemeral RS256 JWKS, `client_credentials` M2M tokens (`POST /oauth2/token`), and synthetic user JWTs (`POST /dev/tokens`) for local Phase 1 development without Docker IdP overhead
- **Safety guard:** Refuses startup (`IllegalStateException`) unless the `local` profile is active, no non-local/non-test profile is active, and `server.address` is strictly loopback (`127.0.0.1`, `localhost`, or `::1`). Never used in pilot or production (replaced by Keycloak or an external OIDC provider via `OIDC_ISSUER_URI`, `OIDC_JWK_SET_URI`, and `OIDC_TOKEN_URI`; see [API_SUMMARY.md](API_SUMMARY.md)).

### 9. **web** (Web UI — Local Development)
- React + TypeScript + Vite app for facility managers and carers, signed in through `dev-auth-server`
- Not part of the Gradle build or `start.sh`; setup, supported workflows and limitations are in [web/README.md](web/README.md)

## 🔧 Technology Stack

- **Java 25 LTS** (Temurin 25; enforced via Gradle Java Toolchain)
- **Spring Boot 4.2.1** (Spring Framework 7, Jackson 3, Hibernate 7, Spring Kafka 4, Spring Data Redis 4)
- **Resilience4j 2.4.0** (`resilience4j-spring-boot4` + AspectJ) & **Spring Cloud Contract WireMock 5.0.3**
- **Apache Kafka 4.4.0** (KRaft mode — ZooKeeper-free)
- **Redis 8.12.2** (Read projections)
- **PostgreSQL 18.7** (Write-side persistence)
- **Gradle 9.9.4** (Checksum-verified wrapper)
- **Docker Compose** (Localhost-only `127.0.0.1` pinned images with immutable digests)

See [docs/STACK_UPGRADE_REVIEW.md](docs/STACK_UPGRADE_REVIEW.md) for the full dependency inventory, security advisories checked, compatibility assessment, migration guide, and rollback steps.

## 🚀 Getting Started

### Prerequisites

- **JDK 25 LTS** (Eclipse Temurin 25 recommended)
- Network access on the first build to download the Gradle distribution and dependencies
- Docker and Docker Compose (v2 `docker compose` or `docker-compose`) for running the local infrastructure (not required for the Gradle unit/integration test suite)

The committed Gradle wrapper uses **Gradle 9.9.4** and verifies the distribution's
SHA-256 checksum. A separate Gradle installation is not required. On Windows,
use `gradlew.bat` instead of `./gradlew`.

### 1. Start Infrastructure

```bash
# Start Kafka 4 (KRaft), Redis 8, PostgreSQL 18, Kafbat Kafka UI, and Redis Insight (localhost-only)
docker compose up -d

# Verify services are running and healthy
docker compose ps
```

### 2. Build the Project

```bash
# Build all modules
./gradlew build

# Build specific module
./gradlew :booking-service:build
```

### 3. Run Services

```bash
# Terminal 0 - Local Synthetic Dev Auth Server (local profile required)
./gradlew :dev-auth-server:bootRun --args='--spring.profiles.active=local'

# Terminal 1 - Booking Service
./gradlew :booking-service:bootRun

# Terminal 2 - Carer Service  
./gradlew :carer-service:bootRun

# Terminal 3 - View Maintenance Service
./gradlew :view-maintenance-service:bootRun

# Terminal 4 - Read API Service
./gradlew :read-api-service:bootRun

# Terminal 5 - Booking Orchestration Service
./gradlew :booking-orchestration-service:bootRun

# Terminal 6 - Invitation Service (Phase 2)
./gradlew :invitation-service:bootRun
```

> **Authentication note:** All API endpoints require an `Authorization: Bearer <jwt>` header signed by the configured OIDC issuer (`http://127.0.0.1:8009` locally). In local dev, mint a synthetic user token via `POST http://127.0.0.1:8009/dev/tokens` (see [API_SUMMARY.md](API_SUMMARY.md)). Internal coordination endpoints (`/book`, `/pullout`, `/availability/block`, `/availability/unblock`) also enforce Dual-JWT (`X-Service-Authorization`) and must be called through `booking-orchestration-service`.

### 4. Verify Deployment

```bash
# Check service health
curl http://localhost:8009/actuator/health  # Dev Auth Server (local)
curl http://localhost:8001/actuator/health  # Booking Service
curl http://localhost:8002/actuator/health  # Carer Service
curl http://localhost:8003/actuator/health  # View Maintenance
curl http://localhost:8004/actuator/health  # Read API
curl http://localhost:8005/actuator/health  # Booking Orchestration
curl http://localhost:8006/actuator/health  # Invitation Service
```

## 📋 Usage Examples

### Create a Carer

```bash
curl -X POST http://localhost:8002/api/carers \
  -H "Content-Type: application/json" \
  -d '{
    "firstName": "John",
    "lastName": "Doe",
    "email": "john.doe@example.com",
    "phone": "+44123456789",
    "location": "London",
    "grade": "RN",
    "qualifications": ["BLS", "ACLS"],
    "visaStatus": "CITIZEN",
    "maxTravelDistance": 50
  }'
```

### Create a Booking

```bash
curl -X POST http://localhost:8001/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "facilityId": "550e8400-e29b-41d4-a716-446655440000",
    "shift": "DAY",
    "startTime": "2027-05-01T08:00:00Z",
    "endTime": "2027-05-01T20:00:00Z",
    "grade": "RN",
    "hourlyRate": 35.00,
    "location": "London",
    "specialRequirements": "ICU experience preferred",
    "requiredQualifications": ["BLS"]
  }'
```

### Query Eligible Shifts

```bash
# Get eligible shifts for a carer
curl http://localhost:8004/api/read/carer/{carerId}/eligible-shifts

# Get eligible carers for a shift
curl http://localhost:8004/api/read/shift/{shiftId}/eligible-carers

# Filter by distance
curl "http://localhost:8004/api/read/carer/{carerId}/eligible-shifts?maxDistance=25&sortByDistance=true"
```

### Assign Carer to Booking (Orchestration)

```bash
# Assign carer to booking with orchestration
# (authoritative shift startTime/endTime are loaded from booking-service; optional client times are ignored)
# Use an ORG_ADMIN or FACILITY_MANAGER token; a CARER cannot assign themselves directly
curl -X POST http://localhost:8005/api/booking-orchestration/assign-carer \
  -H "Content-Type: application/json" \
  -d '{
    "bookingId": "9a103b9a-874f-495c-8999-66e9e35758c5",
    "carerId": "54a86261-e8b2-4e87-80cf-4d845f117af6",
    "bookedBy": "Healthcare Admin"
  }'

# Remove carer from booking
curl -X POST http://localhost:8005/api/booking-orchestration/remove-carer \
  -H "Content-Type: application/json" \
  -d '{
    "bookingId": "9a103b9a-874f-495c-8999-66e9e35758c5",
    "carerId": "54a86261-e8b2-4e87-80cf-4d845f117af6",
    "pulloutReason": "Emergency unavailable",
    "pulloutBy": "Healthcare Admin"
  }'
```

## 🔧 Configuration

### Environment Variables

```bash
# Database URLs
BOOKING_DB_URL=jdbc:postgresql://localhost:5432/booking_db
CARER_DB_URL=jdbc:postgresql://localhost:5433/carer_db
INVITATION_DB_URL=jdbc:postgresql://localhost:5434/invitation_db

# Kafka
KAFKA_BOOTSTRAP_SERVERS=localhost:9092

# Redis
REDIS_HOST=localhost
REDIS_PORT=6379

# OIDC / Dual-JWT Auth (defaults target local dev-auth-server on 127.0.0.1:8009)
OIDC_ISSUER_URI=http://127.0.0.1:8009
OIDC_JWK_SET_URI=http://127.0.0.1:8009/oauth2/jwks
OIDC_TOKEN_URI=http://127.0.0.1:8009/oauth2/token
ORCHESTRATOR_OAUTH2_CLIENT_ID=booking-orchestration-service
ORCHESTRATOR_OAUTH2_CLIENT_SECRET=local-dev-orchestrator-secret
RECONCILER_OAUTH2_CLIENT_ID=booking-orchestration-reconciler
RECONCILER_OAUTH2_CLIENT_SECRET=local-dev-reconciler-secret
INVITATION_OAUTH2_CLIENT_ID=invitation-service
INVITATION_OAUTH2_CLIENT_SECRET=local-dev-invitation-secret

# Carers taking shifts (#80): keep off until every part is merged and the timing tests pass
SHIFT_REQUESTS_ENABLED=false

# Platform Catchment & Carer Travel Radius (UK-first statute miles)
PLATFORM_CATCHMENT_RADIUS_MILES=50
CARER_MAX_TRAVEL_DISTANCE_LIMIT=50
```

### Service Ports

| Service | Port | Purpose |
|---------|------|---------|
| dev-auth-server | 127.0.0.1:8009 | Local-only synthetic OIDC / M2M auth server (`local` profile) |
| booking-service | 127.0.0.1:8001 | Booking write operations |
| carer-service | 127.0.0.1:8002 | Carer write operations |
| view-maintenance-service | 127.0.0.1:8003 | Event processing |
| read-api-service | 127.0.0.1:8004 | Read operations |
| booking-orchestration-service | 127.0.0.1:8005 | Booking coordination |
| invitation-service | 127.0.0.1:8006 | Shift invitation lifecycle (Phase 2) |
| Kafka | 127.0.0.1:9092 | Event streaming |
| Kafka UI (Kafbat) | 127.0.0.1:9080 | Development UI |
| Redis | 127.0.0.1:6379 | Read projections |
| Redis Insight | 127.0.0.1:9081 | Development UI |
| PostgreSQL (Booking) | 127.0.0.1:5432 | Booking data |
| PostgreSQL (Carer) | 127.0.0.1:5433 | Carer data |
| PostgreSQL (Invitation) | 127.0.0.1:5434 | Invitation data (Phase 2) |

### Database Schema Migrations (Flyway)

`booking-service` (`booking_db`), `carer-service` (`carer_db`), and `invitation-service` (`invitation_db`) manage their isolated PostgreSQL schemas with **Flyway 12.11** (`src/main/resources/db/migration/V*.sql`, plus PostgreSQL-specific `db/vendor/postgresql/V*.sql` in `carer-service` and `invitation-service`) and run Hibernate with `spring.jpa.hibernate.ddl-auto: validate`:

- **Fresh databases:**
  - `booking-service` applies `V1`–`V9`: baseline tables (`V1`), constraints & indexes (`V2`), `@Version` optimistic locking (`V3`), `assignment_token` + `booking_idempotency_records` (`V4`), `organisation_id` tenancy & audit columns (`V5`), WGS84 `latitude`/`longitude` (`V6`), UTC `TIMESTAMPTZ` shift times (`V7`), worked-hours/timesheet columns (`V8`), and shift requests, invitation locks and shift settings (`V9`).
  - `carer-service` applies `V1`–`V9`: baseline tables (`V1`), constraints & indexes (`V2`), `@Version` optimistic locking (`V3`), PostgreSQL-only `btree_gist` `EXCLUDE USING gist` half-open `[start_time, end_time)` availability overlap exclusion (`V4`), `carer_idempotency_records` (`V5`), `organisation_id` tenancy & audit columns (`V6`), WGS84 `latitude`/`longitude` (`V7`), UTC `TIMESTAMPTZ` + `tstzrange` availability times (`V8`), and an optional `block_token` on availability blocks (`V9`).
  - `invitation-service` applies `V1`–`V5`: `invitations`, `invitation_soft_exclusion_reasons`, and `invitation_idempotency_records` (`V1`), plus PostgreSQL-only partial unique index enforcing at most one `PENDING` invitation per `(booking_id, carer_id)` (`V2`), the offered shift snapshot columns (`V3`), and the preparing state and lock columns (`V4`, with the unique index extended to `PREPARING` in `V5`).
- **Pre-existing `ddl-auto: update` databases:** With `spring.flyway.baseline-on-migrate: true` and `baseline-version: 1`, Flyway automatically baselines non-empty schemas at version `1` and applies `V2+` in place without dropping data.
- **Operational note:** If a pre-existing database contains legacy rows violating `V2` or `V4` invariants (such as `end_time <= start_time`, `hourly_rate <= 0`, duplicate or overlapping carer availability blocks, or orphan `carer_availability_blocks.carer_id` rows), PostgreSQL rolls back the DDL transaction cleanly without data loss so offending records can be inspected and corrected before re-running startup. `V4` also requires the `btree_gist` extension to be installed or creatable by the migration role.
- **Mixed-version cutover & rollback (`V3`–`V6`):**
  - Drain or replace all older writer instances before migrating (`V3`–`V6`): pre-`V3` writers do not maintain `@Version` or carer row locks, and pre-`V5`/`V6` writers do not populate the non-nullable `organisation_id` / `created_by` columns (which intentionally drop their temporary backfill defaults after migration). An emergency binary rollback past `V5`/`V6` therefore requires restoring a pre-migration backup or applying an explicit operator rollback script rather than running older binaries against the migrated schema.
  - Pre-existing legacy rows backfilled by `V5`/`V6` receive the sentinel nil UUID (`00000000-0000-0000-0000-000000000000`) for `organisation_id`, which fails closed against every authenticated caller. When upgrading a non-empty database, run a reviewed operator SQL migration to reassign those rows to real organisation UUIDs and flush/rebuild Redis projections created before `organisationId` was included.
  - `booking-service`, `carer-service` and `invitation-service` bound PostgreSQL `lock_timeout` (`3s`) and `statement_timeout` (`4s`) below the orchestrator's `5s` client deadline so DDL or row-lock contention fails cleanly rather than hanging or committing after client timeout.

## 🎯 Eligibility Rules

The current view-maintenance rules engine evaluates these matching inputs:

1. **Organisation & Status**: Same non-nil `organisationId`, `OPEN` shift, and `ACTIVE` carer (`INACTIVE`, `SUSPENDED`, or explicit `null` fail closed)
2. **Grade Matching**: Exact clinical grade match between carer and shift
3. **Qualifications**: Carer must hold all required qualifications
4. **Distance & Platform Catchment (UK-first miles, `RM-26` / `#54`)**: Bird's-flight WGS84 Haversine distance (`distanceMiles`) using optional `latitude`/`longitude` (or `0.0` for matching location labels). Distances beyond the configurable hard platform catchment (`PLATFORM_CATCHMENT_RADIUS_MILES`, default **`50` miles**) are hard-excluded (`OUTSIDE_PLATFORM_CATCHMENT`). Carers with no `maxTravelDistance` preference inherit the platform catchment; carers may narrow `maxTravelDistance` below it as a **D-17** soft preference (`EXCEEDS_CARER_TRAVEL_RADIUS`)
5. **Work Authorization**: Derived `WorkAuthorization` tier (`UNRESTRICTED`/`RESTRICTED` pass; `NONE`/missing fail closed; facility-specific sponsorship and UK Student visa weekly hour rules land in Phase 3/5)
6. **Hard Availability**: Half-open `[startTime, endTime)` overlap checks against the carer's committed `BOOKED` shifts (back-to-back shifts allowed)

See [ROADMAP.md](ROADMAP.md) (**D-17**) and [API_SUMMARY.md](API_SUMMARY.md) for the structured hard/soft evaluation contract and planned Phase 2–5 extensions.

## 🧪 Testing

```bash
# Run all Gradle unit and integration tests
./gradlew clean build --no-daemon --max-workers=2

# Run specific module tests
./gradlew :booking-service:test

# Run Python unit tests (synthetic generator + stack security & Compose checks)
python3 -m unittest scripts/test_generate_synthetic_data.py scripts/test_check_stack_security.py -v
python3 scripts/check-stack-security.py --osv

# Preview or run the deterministic, auth-aware synthetic data generator (requires ./start.sh)
python3 scripts/generate-synthetic-data.py --seed 42 --dry-run
python3 scripts/generate-synthetic-data.py --seed 42 --verify --yes

# Run repeatable synthetic end-to-end check against running local services (including dev-auth-server)
python3 scripts/verify-phase0-e2e.py --poll-timeout-seconds 30
```

For full Phase 0 setup, local network-isolation checks, safe teardown, and documented prototype limitations, see [docs/PHASE0_RUNBOOK.md](docs/PHASE0_RUNBOOK.md).

Gradle writes test reports under each module's `build/reports/tests/test/`.
On macOS network shares, Gradle file locking or Spring Boot's class scanning
may fail due to filesystem limitations or `._` metadata files. Use a local
filesystem for the checkout and build outputs in that case.

## 📊 Monitoring

### Development Tools

- **Kafka UI (Kafbat)**: http://localhost:9080 - Monitor Kafka topics and messages
- **Redis Insight**: http://localhost:9081 - Inspect Redis data
- **Spring Boot Actuator**: `/actuator/health`, `/actuator/metrics`

### Key Metrics

- Event processing latency
- Projection update times
- Redis hit rates
- Database connection pools

## 🔄 Event Flow

```
1. Command → Write Service (booking/carer)
2. Write Service → Database + Kafka Event
3. Kafka Event → View Maintenance Service
4. View Maintenance → Apply Rules + Update Redis
5. Client Query → Read API Service → Redis
```

## 🎯 Orchestration Pattern

The booking orchestration service implements a **synchronous orchestration pattern** for complex booking operations:

### Two-Phase Booking Assignment

```
0. Preflight: Verify Carer Access & Tenancy
   - GET from carer-service /api/carers/{carerId} with the caller's user JWT
   - Rejects missing or cross-organisation carers (403/404) before booking
   - Checks hard eligibility and committed availability (409) before booking

1. Phase 1: Assign Booking
   - POST to booking-service /book (optimistically locked)
   - Transitions OPEN -> BOOKED (locking shift times as immutable)
   - Links carer to booking

2. Phase 1b: Load Authoritative Shift Times
   - GET from booking-service /api/bookings/{bookingId}
   - Ignores any client-supplied startTime/endTime

3. Phase 2: Block Carer Availability
   - PUT to carer-service /availability/block
   - Uses the authoritative half-open [startTime, endTime) window from booking-service
   - Re-reads the booking and releases the block if it was cancelled or reassigned meanwhile

4. Rollback on Failure:
   - If Phase 1b or Phase 2 fails → Attempt to pull out the carer from the booking
   - If Phase 1 fails → Return error immediately
   - If compensation fails → Return HTTP 500 with outcome=UNKNOWN (manual intervention required)
```

### Benefits

- **Coordination**: Keeps booking assignment and authoritative availability windows in step
- **Resilience**: Clients classify transient `5xx`/`408`/`429`/timeout errors (retried up to 3 attempts with deterministic `Idempotency-Key` headers and counted by circuit breakers) separately from business `4xx` rejections (never retried and never tripping circuit breakers)
- **Compensation & Unknown Outcomes**: Uses `X-Assignment-Token` on rollback pullouts so stale compensation cannot undo a newer assignment, attempts tokenized cleanup on uncertain Phase 1/Phase 2 timeouts, treats `404` on removal unblock as already satisfied, and surfaces `500 outcome=UNKNOWN` whenever a timed-out write or cleanup cannot be verified (avoiding blind re-booking)

Retries and idempotency keys do **not** make cross-service orchestration atomic: idempotent replays do not re-emit Kafka events lost during a dual-write failure (`RM-01` / `#1`), and mid-flight crashes and unknown outcomes still require durable saga recovery (`RM-11` / `#9`). Dual-JWT service-to-service authorization (`#11`), `org_id`/`facility_ids`/`carer_id` resource ownership scoping (`#25`), and JWT-backed audit actors with system-credential (`internal:reconcile`) rollback compensation (`#26`) are enforced at the owning service boundaries.

## 📈 Scalability Considerations

- **Horizontal Scaling**: All services are stateless
- **Event Replay**: A replay and projection-rebuild strategy is needed for recovery
- **Partitioning**: Kafka topics can be partitioned by entity ID
- **Caching**: Redis projections are designed for fast reads
- **Idempotency**: Event handlers need replay-safe, idempotent processing

## 🛠️ Development

### Adding New Event Types

1. Define event class in `shared/events/`
2. Update producer configuration in write service
3. Add consumer handler in view-maintenance-service
4. Update projection logic

### Extending Eligibility Rules

1. Modify `EligibilityRulesEngine`
2. Update projection calculations
3. Add corresponding tests

## 📄 License

This project is licensed under the **Functional Source License, Version 1.1, MIT Future License (`FSL-1.1-MIT`)** — see [LICENSE](LICENSE) for full terms. Each version allows internal, educational, and non-competing use, prohibits competing commercial products or services, and converts to the MIT License two years after it is made available.

## 🤝 Contributing

1. Fork the repository
2. Create a feature branch
3. Make changes with tests
4. Submit a pull request

---

**Built with ❤️ for scalable healthcare staffing solutions with CQRS architecture and sophisticated booking orchestration**
