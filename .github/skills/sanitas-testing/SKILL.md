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
- For event changes, test applicable duplicate deliveries, version gaps,
  retry/acknowledgement boundaries and recovery. For orchestration, test
  relevant partial failures, retries and failed compensation. Do not promise
  exactly-once behavior from a single mocked test.
- Use independently specified expected results. Keep synthetic fixtures and
  isolated resources per test, including topics and consumer groups. Bound
  asynchronous polling; do not rely on fixed sleeps for correctness.

## Running and reporting

The repository does not currently track a Gradle wrapper. Check the actual
environment and build prerequisites before choosing a command; do not report
an unrun command as passing. Once a wrapper is available, a focused module
test can be run with `./gradlew :booking-service:test`, choosing the affected
module instead. Run broader checks when shared contracts or integration
behavior require them.

For failures, record the revision, environment, minimal synthetic steps,
expected and actual outcomes, relevant redacted errors, and the exact command
and result. Do not attach real personal data, raw event payloads, credentials or
private logs. If a necessary tool or service is unavailable, state what could
not be validated.

Before running a local stack or touching data, follow
[sanitas-security-operations](../sanitas-security-operations/SKILL.md).
