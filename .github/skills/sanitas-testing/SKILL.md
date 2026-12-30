---
name: sanitas-testing
description: Use when writing or running Sanitas tests, reproducing a distributed-system failure, or reporting validation and evidence for a change.
---

# Tests and reproducible evidence

Read [AGENTS.md](../../../AGENTS.md) and inspect the affected tests and
build files. Test the behavior being changed, not a proxy such as a successful
HTTP response or a mocked publish call alone.

## Choose tests

- Use focused unit tests for business rules, validation and state transitions.
  Add regression cases for the bug or behavior changed.
- Use contract and integration tests when behavior depends on service
  boundaries, database transactions, Kafka, Redis or HTTP. Verify authoritative
  state and observable projections separately.
- Minimum test expectations by change type:
  - **Write services (`booking-service`, `carer-service`, `invitation-service`):**
    domain unit tests, `@DataJpaTest` persistence/query tests, and `@WebMvcTest`
    API tests.
  - **Events and projections (`shared`, `view-maintenance-service`,
    `read-api-service`):** Jackson 3 / Spring Kafka 4 serializer round-trip,
    event-handler/projection tests, and Spring Boot context wiring tests.
  - **Orchestration (`booking-orchestration-service`):** WireMock integration
    tests covering the happy path, Phase 2 failure with compensation, and
    failed-compensation error surfacing.
  - **Web app (`web/`):** component tests for the main path, each refusal and the
    unknown outcome. See [sanitas-web](../sanitas-web/SKILL.md).
  - **Commands that race with events or other commands:** a test with a real
    database and a real competitor, not only a mocked conflict. See the traps in
    [sanitas-events-projections](../sanitas-events-projections/SKILL.md).
  - **Security, build or CI gates:** negative-fixture tests proving unsafe
    inputs fail closed.
- For event changes, test applicable duplicate deliveries, version gaps,
  retry/acknowledgement boundaries and recovery. For orchestration, test
  relevant partial failures, retries and failed compensation. Do not promise
  exactly-once behavior from a single mocked test.
- Use independently specified expected results. Keep synthetic fixtures and
  isolated resources per test, including topics and consumer groups. Bound
  asynchronous polling; do not rely on fixed sleeps for correctness.

## Never change a test just to make it pass

- A failing test is right until you can show otherwise. Fix the code first.
- Don't loosen an expected value, disable a test, add a sleep or a retry, or edit
  test data or a checker's list to get a green result.
- When a rule really changed, say so in the pull request under **Changed tests**:
  which expectation, the old and new value, and the decision or issue behind it.
  Without that, the reviewer asks for the test to be put back.
- For a bug, show the new test failing before the fix and passing after it.
- If a test also fails on `main`, say so with the evidence. Don't hide it.

## Sanitas and Spring Boot 4 test pitfalls

- **Advisory read projections & positive controls (`RM-23`):** `ReadProjectionService`
  now returns `404 Not Found` when `CarerData:{id}` / `BookingData:{id}` is missing
  and `200 OK` `PageResponse<T>` (`content: []`) when the entity is projected with
  zero matches. Still treat read projections as eventually consistent and include
  positive control evidence (e.g. matching a control shift) when verifying exclusion
  across async Kafka flows.
- **`@DataJpaTest` datasource, Flyway, and L1 cache traps:** Add
  `@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)`
  and `@ImportAutoConfiguration(FlywayAutoConfiguration.class)` with
  `spring.flyway.enabled=true` and `spring.jpa.hibernate.ddl-auto=validate`
  when using H2 `MODE=PostgreSQL` so tests run against the real Flyway SQL
  migrations rather than `create-drop` or plain H2. Call
  `TestEntityManager.clear()` after `saveAndFlush()` so `findById()` executes a
  real SQL `SELECT` instead of returning the Hibernate L1 cache.
- **Shared Spring test context hygiene:** Reset `CircuitBreakerRegistry` in
  `@BeforeEach` for orchestration tests, and pin `spring.data.redis.host` /
  `spring.data.redis.port` via `@TestPropertySource` when asserting defaults so
  ambient env vars (`REDIS_HOST`, `REDIS_PORT`) do not break tests.
- **Spring Boot 4 / Java 25 test APIs:** `@WebMvcTest` lives in
  `org.springframework.boot.webmvc.test.autoconfigure`; use `@MockitoBean`
  (not removed `@MockBean`); use WireMock 3's `WireMockExtension` +
  `@DynamicPropertySource` (not removed `@AutoConfigureWireMock`); use
  `tools.jackson.databind.json.JsonMapper` for Jackson 3 tests.
- **Fail-closed verification scripts:** Treat HTTP status `0`, connection
  errors, and timeouts as unconfirmed failures (never as rejections), and use
  explicit `if ...: return 1` checks rather than Python `assert`.

## Running and reporting

Check the actual environment and build prerequisites (Java 25 LTS and Gradle
9.9.4 wrapper) before choosing a command; do not report an unrun command as
passing. Common validation commands:

- Project rules, about a second: `python3 scripts/check-project-rules.py`
- Web app: `cd web && npm run typecheck && npm test && npm run build`
- Focused module tests: `./gradlew :booking-service:test --no-daemon`
- Full build and all module tests: `./gradlew build --no-daemon --max-workers=2`
- Stack security, synthetic generator & Compose policy checks:
  `python3 -m unittest scripts/test_generate_synthetic_data.py scripts/test_check_stack_security.py -v` and
  `python3 scripts/check-stack-security.py --osv`
- Deterministic, auth-aware local synthetic dataset & verification (`#114`, requires `./start.sh` with `dev-auth-server`):
  `python3 scripts/generate-synthetic-data.py --seed 42 --verify --yes`
- Repeatable minimal live synthetic E2E (against running localhost services):
  `python3 scripts/verify-phase0-e2e.py --poll-timeout-seconds 30`

For failures, record the revision, environment, minimal synthetic steps,
expected and actual outcomes, relevant redacted errors, and the exact command
and result. Do not attach real personal data, raw event payloads, credentials or
private logs. If a necessary tool or service is unavailable, state what could
not be validated.

Before running a local stack or touching data, follow
[sanitas-local-stack](../sanitas-local-stack/SKILL.md) and
[sanitas-security-operations](../sanitas-security-operations/SKILL.md).
