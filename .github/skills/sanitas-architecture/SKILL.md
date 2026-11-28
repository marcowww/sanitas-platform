---
name: sanitas-architecture
description: Use when changing Sanitas service boundaries, commands, APIs, domain rules, shared contracts or cross-service orchestration.
---

# Service boundaries and domain decisions

Read [AGENTS.md](../../../AGENTS.md) and
[settings.gradle.kts](../../../settings.gradle.kts). Inspect the relevant
implementation before deciding where a change belongs.

## Current structure

- `booking-service` owns booking writes; `carer-service` owns carer writes.
- `booking-orchestration-service` coordinates operations with HTTP calls to
  those services. Its existing compensation is not a durable transaction.
- `shared` contains shared DTOs and event classes.
- `view-maintenance-service` consumes Kafka events and maintains Redis
  projections; `read-api-service` serves projection queries.

These boundaries express the intended separation, not a guarantee that every
current behavior is reliable or secure. Inspect the specific code and tests.

## Change procedure

1. Identify the owning service and authoritative state, the command and its
   possible outcomes, and every affected API, event and projection. An
   eventually consistent projection is advisory: revalidate correctness at
   the write side when a decision requires current state.
2. Validate inputs and domain transitions at the owning boundary. Consider
   concurrency, authorization, retries and failure between service calls.
   Do not assume a distributed workflow can be rolled back like a local
   database transaction.
3. Specify request and response shapes, errors and compatibility for each
   changed contract. A command may produce zero, one or several events; do
   not assume event publication and the database write are atomic.
4. Keep cross-service data minimal. A shared type is a contract, not a reason
   to put service-specific business logic into `shared`.
5. Before changing schemas, plan migration, mixed-version operation, rollback
   and what happens to existing events and projections. Follow
   [sanitas-events-projections](../sanitas-events-projections/SKILL.md) and
   [sanitas-testing](../sanitas-testing/SKILL.md).

## Terminology

Today's code calls a single shift a `Booking`. A future booking/shift split is
described in the optional `ROADMAP.md`; do not treat it as implemented or
rename contracts without an agreed migration. Escalate unresolved product and
eligibility rules rather than inventing policy.
