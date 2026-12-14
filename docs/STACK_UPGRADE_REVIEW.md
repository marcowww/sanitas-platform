# Phase 0 Architecture & Technology Stack Review and Upgrade (Issue #93)

- **Date checked:** `2026-12-05`
- **Scope:** Phase 0 local synthetic end-to-end slice (`shared`, `booking-service`, `carer-service`, `view-maintenance-service`, `read-api-service`, `booking-orchestration-service`, Gradle build, local Docker Compose infrastructure).
- **Operational boundary:** Localhost-only (`127.0.0.1`), synthetic data only. No real staffing, personal data, external deployment, or production access is authorized by this upgrade.

---

## 1. Architecture Summary

Sanitas consists of five Spring Boot microservices plus one shared library module:

| Module | Role | Port | Primary Datastore / Broker |
|---|---|---|---|
| `shared` | Shared event models, read DTOs, decimal utilities | — | — |
| `booking-service` | Authoritative booking writes & Kafka event producer | `127.0.0.1:8001` | PostgreSQL (`127.0.0.1:5432`), Kafka |
| `carer-service` | Authoritative carer & availability writes + Kafka producer | `127.0.0.1:8002` | PostgreSQL (`127.0.0.1:5433`), Kafka |
| `view-maintenance-service` | Kafka consumer updating advisory Redis eligibility projections | `127.0.0.1:8003` | Kafka, Redis (`127.0.0.1:6379`) |
| `read-api-service` | Read-only query API over advisory Redis projections | `127.0.0.1:8004` | Redis (`127.0.0.1:6379`) |
| `booking-orchestration-service` | Synchronous HTTP two-phase assignment/pullout orchestrator | `127.0.0.1:8005` | HTTP to `booking-service` & `carer-service` |

> **Architectural note:** `read-api-service` previously inherited `spring-kafka` from the root Gradle script despite having zero Kafka producers or consumers. That unused dependency has been removed to shrink its transitive attack surface. `booking-orchestration-service` previously duplicated Spring Boot plugin declarations outside the shared root configuration (RM-28); plugin management is now unified in `build.gradle.kts`, and `spring-boot-starter-aspectj` is declared so Resilience4j `@CircuitBreaker` and `@Retry` annotations are active.

---

## 2. Baseline vs. Upgraded Stack Inventory (Checked 2026-12-05)

### 2.1 Runtime, Build, Framework, and Libraries

| Component | Baseline | Baseline Status (2026-12-05) | Upgraded Target | Target Support Horizon | Authoritative Source |
|---|---|---|---|---|---|
| Java LTS | Java 17 (`sourceCompatibility`) | Temurin 17 LTS supported to Jan 2029 (owner approved upgrade to Java 25 LTS) | **Java 25 LTS** (Temurin `25.0.5.1+2-LTS`, Gradle toolchain) | Free Temurin LTS through at least **Sep 2031** | [Adoptium Release Roadmap](https://adoptium.net/support/) |
| Gradle Wrapper | `8.5` | Does not support Java 25; superseded by Gradle 9.x | **`9.9.3`** (SHA-256 verified dist & wrapper JAR) | Active current line; runs on JVM 17–26 | [Gradle Releases](https://services.gradle.org/versions/current) |
| Spring Boot / BOM | `3.2.0` | **EOL** (OSS ended Dec 31, 2024; commercial ended Dec 31, 2025) | **`4.1.3`** | Free OSS support through **Jul 31, 2027** (Commercial to Jul 2028) | [Spring Boot Support](https://spring.io/projects/spring-boot#support) |
| Spring Dependency Mgmt Plugin | `1.1.4` | Superseded | **`1.1.7`** | Active current release | [Gradle Plugin Portal](https://plugins.gradle.org/plugin/io.spring.dependency-management) |
| Spring Framework | `6.1.1` (transitive) | **EOL**; 15+ web/webmvc/webflux/core/expression GHSAs | **`7.0.11`** (Boot BOM) | Supported with Spring Boot 4.1.x | Spring Boot 4.1.3 BOM |
| Spring Kafka / Kafka Clients | `3.1.0` / `3.6.0` | Legacy 3.x; `kafka-clients:3.6.0` has 4 GHSAs | **`4.1.3`** / **`4.2.2`** (Boot BOM) | Supported with Spring Boot 4.1.x & Kafka 4.x | Spring Boot 4.1.3 BOM |
| Kafka Compression Codecs | `org.lz4:lz4-java:1.8.0`, `snappy-java:1.1.10.4` | 11 combined GHSAs | **`at.yawk.lz4:lz4-java:1.15.0`**, **`snappy-java:1.1.10.12`** (explicit CVE constraints) | Remediates 6 CVEs present in `kafka-clients:4.2.2` defaults | OSV.dev / Maven Central |
| Jackson | `2.15.2` / `2.15.3` (pinned override) | Outdated; 15 GHSAs across core/databind | **Jackson 3 (`3.1.8`, `tools.jackson.*`)** (Boot BOM) | Native default in Spring Boot 4 | Spring Boot 4.1.3 BOM |
| Hibernate ORM | `6.3.1.Final` (transitive) | Outdated | **`7.4.15.Final`** (Boot BOM) | Supported with Spring Boot 4.1.x | Spring Boot 4.1.3 BOM |
| Lettuce (Redis Client) | `6.2.4.RELEASE` (pinned override) | Outdated; incompatible with Spring Data Redis 4 | **`7.5.2.RELEASE`** (Boot BOM) | Supported with Spring Data 2026.0.3 | Spring Boot 4.1.3 BOM |
| PostgreSQL JDBC Driver | `42.6.0` (pinned override) | Vulnerable (`GHSA-24rp-q3w6-vc56`, `GHSA-98qh-xjc8-98pq`) | **`42.7.14`** (Boot BOM) | Active patched release | Spring Boot 4.1.3 BOM |
| Flyway | `9.21.1` (pinned override; unused) | Outdated; pre-database-module split; no SQL migrations exist | **Removed until `RM-24`** (Spring Boot 4.1.3 BOM manages Flyway `12.4.0`) | Add `spring-boot-starter-flyway` + `flyway-database-postgresql` with SQL migrations in `RM-24` | Spring Boot 4.1.3 BOM |
| Resilience4j | `2.1.0` (`resilience4j-spring-boot3`, no AOP starter) | Spring Boot 3 only; annotations inactive without AOP | **`2.4.0`** (`resilience4j-bom` + `resilience4j-spring-boot4` + `spring-boot-starter-aspectj`; retries kept at `maxAttempts: 1` & fallbacks narrowed to `CallNotPermittedException` until `RM-13`) | Current Spring Boot 4 release | [Resilience4j Releases](https://github.com/resilience4j/resilience4j/releases) |
| Spring Cloud Contract WireMock | `4.0.4` (`wiremock-jre8-standalone:2.35.0`) | Mismatched even for Boot 3.2; WireMock 2 has `GHSA-pmxq-pj47-j8j4` | **`5.0.3`** via `spring-cloud-contract-dependencies:5.0.3` (`wiremock-standalone:3.13.2`) | Aligned with Spring Boot 4.1.x | [Spring Cloud Contract](https://spring.io/projects/spring-cloud-contract) |
| JUnit / Mockito / H2 | `5.9.2` / `5.1.1` / `2.2.220` (pinned overrides) | Outdated overrides over BOM | **`6.0.3`** / **`5.23.0`** / **`2.4.240`** (Boot BOM) | Managed by Spring Boot 4.1.3 BOM | Spring Boot 4.1.3 BOM |
| Embedded Tomcat / Netty / Logback | `10.1.16` / `4.1.101.Final` / `1.4.11` | **80+ combined GHSAs** | **`11.0.27`** / **`4.2.20.Final`** / **`1.5.38`** (Boot BOM) | Zero OSV advisories as of 2026-12-05 | Spring Boot 4.1.3 BOM |

### 2.2 Container Images (`docker-compose.yml`, Updated `2026-12-14`)

All Compose services bind published host ports strictly to `127.0.0.1`, set `security_opt: [no-new-privileges:true]`, and pin both an explicit version tag and an immutable multi-arch OCI manifest digest. All four core infrastructure services (`kafka`, `redis`, `postgres-booking`, `postgres-carer`) declare container healthchecks:

| Service | Baseline Image | Baseline Issue | Upgraded Pinned Image & Digest | Support / Rationale |
|---|---|---|---|---|
| ZooKeeper | `confluentinc/cp-zookeeper:7.4.0` | EOL; ZooKeeper removed in Kafka 4.0 and Confluent 8.0 | **Removed** | Replaced by Apache Kafka 4.4.0 KRaft mode (owner approved) |
| Kafka | `confluentinc/cp-kafka:7.4.0` | EOL; ZooKeeper-dependent; published on `0.0.0.0:9092,9101` | `apache/kafka:4.4.0@sha256:833b867a9585a141da455dc2b57431c65cbccb27f11c91f694444cca9f777e0f` | Official upstream Apache Kafka 4.4.0 KRaft; bound to `127.0.0.1:9092` |
| Redis | `redis:7-alpine` | Floating major tag; published on `0.0.0.0:6379` | `redis:8.12.1-alpine@sha256:87c61606a75b9881ae72965b6c1e3a6d676294877cad108035812c34b06b7434` | Active Redis 8 stable line; bound to `127.0.0.1:6379` |
| PostgreSQL (Booking & Carer) | `postgres:15-alpine` | Floating major tag; PG 15 EOL Nov 2027; published on `0.0.0.0` | `postgres:18.7-alpine@sha256:160c9d77c84f677c94b26bd4756374f9e5a482a2d225b727776e4d8ad864bf58` | Latest PostgreSQL 18.x release, supported through **Nov 2030**, officially supported by Flyway `12.4.0` (Spring Boot `4.1.3` BOM); uses PG 18 `/var/lib/postgresql` mount layout with versioned volumes (`postgres_*_18_data`) |
| Kafka UI | `provectuslabs/kafka-ui:latest` | Unmaintained since Apr 2024; floating `:latest` | `ghcr.io/kafbat/kafka-ui:v1.5.1@sha256:c0585fdfed6a9b8adedc3b0965113d4a84f292d61e58a2c7dcc603394defb7d1` | Actively maintained community successor; bound to `127.0.0.1:9080` |
| Redis UI | `rediscommander/redis-commander:latest` | Stale Docker Hub image; floating `:latest` | `redis/redisinsight:3.10.2@sha256:2c4684628233e6f3aee1d8279b54cd19f420afb64b8ce6d9cc477919c234373d` | Official actively maintained Redis GUI; mapped to `127.0.0.1:9081 -> 5540` |

### 2.3 Deferred Upgrades & Documented Trade-offs

- **Spring Boot `4.2.0` (deferred in favor of `4.1.3`):** `4.2.0` is an initial `.0` release (Nov 19, 2026) whereas `4.1.3` is a stabilized patch release supported through July 31, 2027 with aligned Spring Cloud Contract `5.0.3` and Resilience4j `2.4.0`. Re-evaluate moving to `4.2.x` after `4.2.2+` matures.
- **PostgreSQL `19.0-alpine` (deferred in favor of `18.7-alpine`):** Flyway `12.4.0` (managed by the Spring Boot `4.1.3` BOM) currently declares PostgreSQL major-version support up through PostgreSQL `18` (`recommendFlywayUpgradeIfNecessaryForMajorVersion("18")`). `.github/dependabot.yml` tracks `postgres` `18.x` patch releases while ignoring `>= 19.0.0` until the Spring Boot BOM ships a Flyway release that officially supports PostgreSQL 19.
- **Database schema migrations (`RM-24`, completed in `#15`):** Spring Boot 4 modularized Flyway auto-configuration into `spring-boot-starter-flyway`; `RM-24` added BOM-managed `spring-boot-starter-flyway` + `flyway-database-postgresql` (`12.4.0`), `V1`/`V2` SQL migrations, and `ddl-auto: validate` for `booking-service` and `carer-service`. Compose environment variables support overriding dev credentials without hardcoding them in commands (`RM-16` / `#12` handles production profile and secret hardening).
- **Orchestrator retries & error classification (`RM-13`):** Enabling `spring-boot-starter-aspectj` activated Resilience4j AOP annotations. To prevent unsafe retries against non-idempotent POST/PUT write endpoints and preserve downstream domain error messages, `maxAttempts` is set to `1` and circuit-breaker fallbacks are narrowed to `CallNotPermittedException` until `RM-13` adds idempotency keys and 4xx/5xx error classification.

---

## 3. Security Advisory Audit Summary (Checked 2026-12-05)

### 3.1 Maven Dependency Audit (OSV.dev)

- **Baseline (`Spring Boot 3.2.0` + pinned overrides):** `237` unique resolved Maven coordinates across `runtimeClasspath` and `testRuntimeClasspath` for all six modules; **`52` coordinates matched known OSV/GHSA advisories** (including Tomcat `10.1.16` with 39 advisories, Netty `4.1.101.Final` with 40+ advisories, Spring Framework `6.1.1`, Jackson `2.15.2`/`2.15.3`, Logback `1.4.11`, PostgreSQL `42.6.0`, Kafka `3.6.0`, ZooKeeper `3.8.3`, LZ4 `1.8.0`, Snappy `1.1.10.4`, WireMock `2.35.0`).
- **Upgraded (`Spring Boot 4.1.3` + BOM alignment + 2 Kafka codec CVE constraints):**
  - Initial Spring Boot `4.1.3` scan reduced vulnerable coordinates from `52` to `2` (`at.yawk.lz4:lz4-java:1.11.2` and `org.xerial.snappy:snappy-java:1.1.10.7`, transitive from `kafka-clients:4.2.2`).
  - Adding targeted Gradle constraints to `at.yawk.lz4:lz4-java:1.15.0` (fixes `CVE-2026-106449`, `CVE-2026-106450`, `CVE-2026-106451`) and `org.xerial.snappy:snappy-java:1.1.10.12` (fixes `CVE-2026-93451`, `CVE-2026-108106`, `CVE-2026-116590`) reduced known OSV advisories to **`0` across all 263 resolved Maven coordinates**.

### 3.2 Container Image Vulnerability Scan (Trivy `0.69.3`, `--severity HIGH,CRITICAL --ignore-unfixed`, Checked 2026-12-05)

All five unique pinned Compose images were scanned directly with `aquasec/trivy:0.69.3` (`--severity HIGH,CRITICAL --ignore-unfixed`):

| Pinned Image | Fixed `HIGH` | Fixed `CRITICAL` | Unresolved Risk Notes |
|---|---|---|---|
| `apache/kafka:4.4.0@sha256:833b867a...` | 20 | 1 | Upstream Alpine 3.24.2 OS & bundled Kafka server JARs |
| `redis:8.12.0-alpine@sha256:5af80107...` | 7 | 0 | Upstream Alpine OS packages |
| `postgres:17.12-alpine@sha256:f9cf3e1f...` | 39 | 1 | Upstream Alpine OS packages |
| `ghcr.io/kafbat/kafka-ui:v1.5.1@sha256:c0585fdf...` | 11 | 2 | Upstream Java/OS packages (optional local dev UI) |
| `redis/redisinsight:3.10.2@sha256:2c468462...` | 36 | 1 | Upstream Node/OS packages + bundled TLS test fixture (`__fixtures__/localhost-only-tls.js`) |

- **Mitigation & boundary:** All containers are strictly **localhost-only (`127.0.0.1`)** synthetic Phase 0 development dependencies with `no-new-privileges:true`. Because Phase 0 is a local synthetic environment (not production), upstream third-party image CVEs are tracked via **weekly scheduled/manual advisory Trivy scans** plus Dependabot `docker-compose` updates rather than blocking feature PR pipelines with manual `.trivyignore` churn.

### 3.3 Ongoing Review Mechanism Added (Fast Phase 0 PR Gate + Weekly Image Visibility)

- `.github/dependabot.yml` (weekly updates for Gradle, Docker Compose, and GitHub Actions).
- `.github/workflows/dependency-and-security-review.yml` (read-only `pull_request` + weekly schedule; all GitHub Actions pinned by immutable 40-char commit SHA with `persist-credentials: false`):
  - **PR gate (fast & blocking):** Java 25 build/tests, Gradle wrapper validation, stack checker self-tests (`scripts/test_check_stack_security.py`), and `scripts/check-stack-security.py --osv` (wrapper checksums, pinned digests, `127.0.0.1` ports, complete Gradle dependency resolution, and `0` Maven OSV advisories).
  - **Weekly / manual audit (advisory):** Matrix Trivy `v0.36.0` image scan covering every unique pinned Compose image without slowing or breaking Phase 0 PRs.
- `scripts/check-stack-security.py` & `scripts/test_check_stack_security.py` (repeatable local/CI verification and negative-fixture unit tests).

### 3.4 Deferred to Phase 1 (Pilot Safety Gate) & Phase 9 (Hardening) Security Backlog

Recorded here so production-grade hardening stays tracked without hindering Phase 0 velocity:
- **Blocking container image CVE gates, SBOM/VEX, and hardened/managed datastores** (replace local dev UIs and Alpine third-party images before any real-user pilot or external exposure — tracked under `RM-16`, `RM-32` / #65, `RM-35` / #67).
- **Adversarial container/runtime confinement policies** (e.g., named-volume `driver_opts` host-bind inspection, read-only rootfs, seccomp/AppArmor, non-root UID enforcement — Phase 1/9 deployment hardening).
- **Orchestrator resilience, idempotency keys, and durable saga recovery** (this PR keeps non-idempotent write retries disabled at `maxAttempts: 1`, narrows forward circuit-breaker fallbacks to `CallNotPermittedException`, and keeps compensating `pulloutCarer`/`unblockAvailability` unblocked by forward-path breaker trips; full saga/retry/error-classification redesign remains tracked under `RM-11` / #9, `RM-13`, `RM-28`).

---

## 4. Compatibility, Migration, Mixed-Version, and Rollback Guidance

### 4.1 API, Serialization, HTTP, Kafka, Redis, and PostgreSQL Compatibility

- **REST HTTP APIs:** Request and response JSON shapes are preserved. `DecimalMapDeserializer` was migrated from Jackson 2 (`JsonDeserializer`) to Jackson 3 (`ValueDeserializer`) using token-level parsing with `parser.getDecimalValue()` so high-precision decimal `hourlyRate` updates remain exact without float rounding.
- **Kafka Event Serialization:** Producers and consumers migrated from Spring Kafka 3 `JsonSerializer`/`JsonDeserializer` (Jackson 2) to Spring Kafka 4 `JacksonJsonSerializer`/`JacksonJsonDeserializer` (Jackson 3), preserving the existing `spring.json.type.mapping` aliases (`BookingCreated`, `BookingModified`, `BookingCancelled`, `BookingBooked`, `BookingPullout`, `NewCarer`, `CarerUpdated`), `spring.json.trusted.packages`, and `@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")`.
- **HTTP Orchestration:** `booking-orchestration-service` migrated from `spring-boot-starter-webflux` + `resilience4j-spring-boot3` to `spring-boot-starter-webclient` + `resilience4j-spring-boot4:2.4.0` + `spring-boot-starter-aspectj`. WireMock contract tests migrated to `spring-cloud-contract-dependencies:5.0.3` with WireMock 3's JUnit `WireMockExtension` (`@AutoConfigureWireMock` was removed in Spring Cloud Contract 5).
- **Redis Projections:** Migrated `spring.redis.*` to `spring.data.redis.*` (mandatory in Spring Boot 4) and replaced deprecated `TimeUnit` TTL overloads with `Duration.ofHours(24)`. Redis key names (`AvailableShiftsPerCarer:*`, `EligibleCarersPerShift:*`, `CarerData:*`, `BookingData:*`) and JSON payload structures remain compatible with Redis 8.
- **PostgreSQL & Hibernate 7:** Removed explicit `org.hibernate.dialect.PostgreSQLDialect` property (Hibernate 7 auto-detects PostgreSQL). Flyway `12.4.0` (`V1`/`V2` migrations) and Hibernate `ddl-auto: validate` are verified against PostgreSQL `18.7-alpine`.

### 4.2 Database & Broker Migration and Data Preservation

> **Safety warning:** Do **not** assume Kafka event replay or orchestrator compensation is safe for recovery (see `ROADMAP.md` RM-01, RM-05, RM-11). Handlers are not yet idempotent/ordered, and database writes are not atomic with Kafka publication.

- **Pre-switch shutdown of legacy Compose stack (required):**
  - Because `zookeeper` and `redis-commander` were removed/replaced in the upgraded `docker-compose.yml`, running `docker compose up -d` directly on top of a running legacy stack leaves them as orphaned containers holding ports `2181` and `9081` (blocking `redis-insight`).
  - After verifying ownership and authorization on the target machine, stop the five Spring Boot services and run `docker compose down` **without `-v`** against the legacy Compose file (preserving legacy volumes) before pulling and starting the upgraded `docker-compose.yml`.

- **Kafka (Confluent 7.4 ZooKeeper → Apache Kafka 4.4.0 KRaft):**
  - Direct in-place binary reuse of a ZooKeeper-backed Kafka 7.4 data directory by Kafka 4.4.0 is **not supported** (Apache Kafka 4.0 removed ZooKeeper).
  - For Phase 0 local synthetic data, `docker-compose.yml` uses a dedicated `kafka_kraft_data` volume so legacy ZooKeeper volumes are never mutated in place.
  - If upgrading a persistent environment with retained data, an intermediate bridge cluster on Kafka 3.9.x / Confluent 7.9.x is required to perform ZooKeeper-to-KRaft metadata migration before moving to Kafka 4.x.
- **PostgreSQL (`15-alpine` / `17.12-alpine` → `18.7-alpine`):**
  - PostgreSQL major versions cannot mount older `PGDATA` directories directly, and official PostgreSQL 18 images mount persistent volumes at `/var/lib/postgresql` (storing the cluster in `/var/lib/postgresql/18/docker`) rather than `/var/lib/postgresql/data`.
  - `docker-compose.yml` uses fresh versioned volumes (`postgres_booking_18_data`, `postgres_carer_18_data`) mounted at `/var/lib/postgresql` so any prior PostgreSQL 15/17 volumes (`postgres_*_data`, `postgres_*_17_data`) remain untouched until explicitly retired.
  - To preserve data across a major upgrade, export before switching Compose versions (`pg_dump --format=custom`), start PostgreSQL 18, and import (`pg_restore`) into the new databases.
- **Redis (`7-alpine` → `8.12.0-alpine`):**
  - Redis projections are advisory derived data with a 24h TTL (`RM-08`). `docker-compose.yml` uses a fresh versioned volume (`redis_8_data`) so Redis 8 RDB v12 files never overwrite legacy Redis 7 `redis_data` volumes, keeping rollback clean. Before upgrading a stateful Redis instance, back up the AOF/RDB files or recreate synthetic data after startup rather than relying on unverified Kafka replay.

### 4.3 Mixed-Version Operation & Rollback

- **Mixed-version operation:** All five services share the `shared` module and should be upgraded together in lockstep. While Jackson 3 JSON wire output matches Jackson 2 for existing DTOs/events, running mixed Spring Boot 3.2 and 4.1 instances is not tested or supported for Phase 0.
- **Rollback procedure:**
  1. Stop the five Spring Boot services (`./stop.sh` or stop individual processes).
  2. Check out the pre-upgrade commit (`3d263c5`) using Java 17 (`JAVA_HOME` pointing to JDK 17).
  3. Bring up the previous `docker-compose.yml`; because the upgraded Compose file uses separate volume names (`kafka_kraft_data`, `redis_8_data`, `postgres_booking_18_data`, `postgres_carer_18_data`), legacy Redis 7 and PostgreSQL 15/17 volumes remain intact unless manually deleted.
  4. Never run `scripts/cleanup-datastores.sh` during rollback unless explicitly authorized on confirmed disposable local containers.

---

## 5. Coordination with Related Issues

- **Issue #67 (`RM-35: Dependency hygiene`):** This PR delivers the Phase 0 dependency hygiene portion (removing BOM overrides, upgrading out-of-support Spring Boot 3.2.0 and mismatched WireMock 4.0.4, eliminating `:latest` container tags, and adding automated dependency/vulnerability checks). Phase 9 hardening (containerized service Dockerfiles, production SBOM/signing policies) remains under #67 / #65.
- **Issue #89 (baseline `EligibilityRulesEngineTest` compile failure):** Verified already fixed on `main` (`3d263c5`); baseline Java 17 Gradle 8.5 `./gradlew build` passed prior to upgrade changes.
- **Issue #75 (Phase 0 end-to-end synthetic workflow):** Preserves the existing single-shift CQRS and orchestration workflow without adding invitations or new aggregates. Adds JVM integration tests across all 5 services plus `scripts/verify-phase0-e2e.py` for repeatable live-stack verification.
- **Phase 0 Milestone Java criterion:** Updated from Java 17 to **Java 25 LTS** per explicit owner approval on `2026-12-05`.

---

## 6. Validation Evidence & Environment Limitations

- **Verified locally (Temurin `25.0.5.1+2-LTS`, Linux x86_64):**
  - Baseline check on Temurin `17.0.21.1+2`: `./gradlew build --no-daemon --max-workers=2` passed (confirming #89 resolved).
  - Upgraded Gradle wrapper integrity: `gradle-wrapper.jar` SHA-256 verified against `services.gradle.org/distributions/gradle-9.9.3-wrapper.jar.sha256` (`621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8`).
  - Upgraded full build & tests: `./gradlew clean build --no-daemon --max-workers=2` passed across all 6 modules, including:
    - `shared`: `DecimalMapDeserializerTest` (Jackson 3 high-precision decimals, nested structures, nulls, `convertValue`, unexpected tokens & truncated JSON)
    - `booking-service`: `BookingServiceTest`, `BookingControllerTest` (`@WebMvcTest`), `BookingRepositoryJpaTest` (`@DataJpaTest` with `@AutoConfigureTestDatabase(replace = NONE)` on H2 `MODE=PostgreSQL` + `TestEntityManager.clear()` SQL reload under Hibernate 7)
    - `carer-service`: `CarerServiceIntegrationTest` (`@DataJpaTest` with `@AutoConfigureTestDatabase(replace = NONE)` on H2 `MODE=PostgreSQL` + overlap rejection)
    - `view-maintenance-service`: `EligibilityRulesEngineTest`, `BookingEventHandlerTest`, `SyntheticEventFlowIntegrationTest` (Spring Kafka 4 `JacksonJsonSerializer`/`JacksonJsonDeserializer` round-trip + eligible/ineligible matching + booking conflict resolution), `ViewMaintenanceContextTest` (`@SpringBootTest` property binding & auto-configuration)
    - `read-api-service`: `ReadApiControllerTest` (`@WebMvcTest` over Jackson 3), `ReadProjectionServiceTest` (direct Jackson 3 deserialization, sorting, filtering & error handling), `ReadApiContextTest` (`@SpringBootTest` Jackson 3 & Redis wiring)
    - `booking-orchestration-service`: `BookingOrchestrationIntegrationTest` (`@SpringBootTest` + WireMock 3 + Resilience4j 2.4.0 AOP covering happy path, availability failure with rollback preserving error reason, and failed-compensation manual-intervention error)
  - Security & hygiene scan: `python3 -m unittest scripts/test_check_stack_security.py` (`5 tests, OK`) and `python3 scripts/check-stack-security.py --osv` verified wrapper checksums, Compose security policies (`no-new-privileges:true`, no privileged/host namespaces/socket mounts), immutable Compose image digests, `127.0.0.1` port bindings, complete Gradle dependency resolution, and `0` OSV advisories across all 263 resolved Maven coordinates.
  - Script validation: `bash -n start.sh stop.sh` and `python3 -m py_compile scripts/check-stack-security.py scripts/test_check_stack_security.py scripts/verify-phase0-e2e.py` passed.
  - **Live Docker Compose + 5-service synthetic E2E verification (Linux x86_64, `newgrp docker`, Docker Compose `5.6.1`, Temurin `25.0.5.1+2-LTS`, branch `issue-93-stack-upgrade`):**
    - `docker compose up -d --wait` pulled all 6 pinned immutable-digest images (`apache/kafka:4.4.0`, `redis:8.12.0-alpine`, `postgres:17.12-alpine` x2, `ghcr.io/kafbat/kafka-ui:v1.5.1`, `redis/redisinsight:3.10.2`) and passed all 4 core infrastructure healthchecks.
    - All 5 Spring Boot `4.1.3` services booted to `UP` (`8001`–`8005`), both Dev UIs returned `HTTP 200` (`9080`, `9081`), and `ss -tln` confirmed all 11 listening sockets bound strictly to `127.0.0.1`.
    - `python3 scripts/verify-phase0-e2e.py --poll-timeout-seconds 30` **PASSED** all 6 checks end-to-end: service health, synthetic RN & HCA carers, synthetic RN shift + matching HCA control shift, positive Kafka 4 KRaft → Redis 8 projection convergence for BOTH carers with mutual grade exclusion on all four read queries (`/api/read/shift/{rn|hca}/eligible-carers` and `/api/read/carer/{rn|hca}/eligible-shifts`), orchestrated assignment verified on authoritative `booking-service` (`BOOKED`), `carer-service` availability block, and post-booking projection convergence, plus confirmed `HTTP 400` (`success=false`) conflicting-assignment rejection with unchanged authoritative state.
    - Temporary containers and volumes were cleanly removed afterward (`docker compose down -v`).
  - **Container image vulnerability scan:** Executed `aquasec/trivy:0.69.3 image --severity HIGH,CRITICAL --ignore-unfixed` against all 5 unique pinned Compose images (exact counts recorded in Section 3.2; ongoing scanning runs on the weekly advisory CI schedule rather than blocking Phase 0 PRs).
