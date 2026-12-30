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

## Traps we have already hit

Each of these reached a pull request. For any change that books, releases,
invites, cancels, deletes or handles events, answer the question on each line.

- **Old event, new record.** A new consumer group starts from the beginning and
  replays the topic, so an old `BookingBooked` closed a newer invitation (#131).
  *Does the handler skip events older than the record it changes?*
- **The event arrives while the command is still running.** Accepting an
  invitation and the consumer changed the same rows. With 8 competing
  invitations, 39 of 40 accepts reported a failure although the carer was booked
  (#131). *Is the main result committed by itself, before the follow-up work?*
- **Trusting that an event was already processed.** A shift was changed and
  accepted at once, and the carer was booked on terms they never saw (#131).
  *Does the command check the owning service's current state?*
- **Reading a half-finished booking.** The orchestrator books first, then blocks
  the carer's time, and undoes the booking if that fails. A `BOOKED` shift
  without a time block isn't settled (#131, #9). *Are both checked?*
- **Two answers at once.** A withdrawal during an accept left the invitation
  `WITHDRAWN` and the shift `BOOKED` (#131). *Which record wins, and do both
  people get that answer?*
- **Two listeners, one projection.** Carer and booking events overwrote each
  other's results (#125). *Does the write use `ProjectionMutationLock`, and does
  it read again inside the lock?*
- **Deleting something others refer to.** A deleted carer stayed assigned to a
  shift, and a late event brought them back into Redis (#123). *What else holds
  this ID?*
- **Topics and offsets.** A topic created with one partition and expanded later
  can lose events for a consumer that starts at `latest` (#123). *Do all
  consumers declare the topic and start at `earliest`?*
- **An unmapped event type** stops the consumer at that message (#127). *Is every
  type on the topic in `spring.json.type.mapping`, in every consumer?*
- **Personal data in events.** Exact coordinates and free text were published
  (#125, #127). *Does any consumer need this field?*

`scripts/check-project-rules.py` covers the last three in part: topic setup, type
mappings and new text fields. Nothing automatic covers the timing questions.

One known problem is still open: the reasons people type when they cancel or change
a shift, remove a carer or edit a carer are sent in events, and no consumer reads
them. Don't add more, and don't start reading them.

Reproduce timing problems with many real, overlapping requests against
PostgreSQL and Kafka, and report the counts. A mocked conflict proves only that
the mock was called.

## Verify

Use focused tests with synthetic events to exercise the contract above, including
duplicate delivery, relevant ordering gaps and recovery boundaries. Rebuild
equivalence is meaningful only if the retained event history or snapshot has
all required data and ordering; do not assume arbitrary permutations converge.
Use bounded waits and report what was actually observed. See
[sanitas-testing](../sanitas-testing/SKILL.md).
