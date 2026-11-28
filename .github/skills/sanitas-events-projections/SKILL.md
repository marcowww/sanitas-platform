---
name: sanitas-events-projections
description: Use when adding or changing Kafka events, consumers, Redis projections, event delivery guarantees, replay or recovery in Sanitas.
---

# Events and projections

Read [sanitas-architecture](../sanitas-architecture/SKILL.md) and inspect the
producer, consumer, configuration and persisted data. Existing event delivery,
deduplication and recovery are not guaranteed merely because this skill
describes them.

## Plan the contract

1. Identify the source of truth, event key, consumers, data classification and
   ordering scope. Document required fields, versions and compatibility for
   existing producers and consumers. Avoid personal data unless required.
2. Define what happens when the database write succeeds but publication fails,
   or the process stops between those steps. Where reliable publication is
   required, design and test a durable mechanism, such as a transactional
   outbox or suitable change data capture. Do not assume a database transaction
   makes a Kafka send atomic.
3. For each handler, specify duplicate delivery, stale events, version gaps,
   missing prerequisites, malformed input and transient failures. Decide
   whether each case is ignored, retried, held for recovery or sent for
   investigation; never silently acknowledge lost work as success.
4. Make projection updates and any deduplication markers safe together under
   the intended concurrency and retry model. Consider interruption between
   writes and offset acknowledgement. Avoid unbounded scans on hot paths.
5. Define expiry, freshness, missing data and recovery behavior. Redis
   projections are derived state; a TTL is safe only when the lifecycle and
   rebuild or refresh strategy support it.

## Verify

Use focused tests with synthetic events to exercise the contract above, including
duplicate delivery, relevant ordering gaps and recovery boundaries. Rebuild
equivalence is meaningful only if the retained event history or snapshot has
all required data and ordering; do not assume arbitrary permutations converge.
Use bounded waits and report what was actually observed. See
[sanitas-testing](../sanitas-testing/SKILL.md).
