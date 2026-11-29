# Phase 0 synthetic invitation demo

This repeatable local scenario creates two synthetic professionals and one
synthetic shift, observes the eligibility projection, invites the eligible
professional, accepts the invitation and verifies both the booking write and
availability state. It also checks that a mismatched-grade professional is not
eligible. It is a demonstration only, not a staffing workflow or evidence of
pilot readiness.

## Prerequisites and run

Use Java 17, Python 3, `curl`, `ss`, Docker Engine and the Docker Compose v2
plugin. The Compose images are pulled on first use. Run from a Linux host with
the Docker daemon available:

```sh
./scripts/phase0-demo.sh
```

For the focused unit tests without starting local infrastructure, run:

```sh
./gradlew :booking-service:test :view-maintenance-service:test :booking-orchestration-service:test
```

The script builds the services with the Gradle wrapper, creates a unique
Compose project for Kafka, Redis and two PostgreSQL instances, and starts the
five Spring services on separately selected ports. Datastore ports are
published only on `127.0.0.1`; application services explicitly bind to
`127.0.0.1`. Before running the scenario, the script verifies those published
datastore bindings and application listening addresses. It uses generated
database passwords and a unique Kafka consumer group. On exit it stops only
the application processes and Compose project created by this run. It does not
use or reset `docker-compose.yml`, shared databases, persistent volumes or
`scripts/cleanup-datastores.sh`.

The Python scenario uses only synthetic names and `.invalid` email addresses.
It polls asynchronous projections for at most 60 seconds. A missing or
delayed projection, service error, or unconfirmed accept is reported as a
failure; it is never treated as a successful assignment. Assignment is
confirmed only when the booking write API shows the accepting professional
booked and the carer write API shows the matching availability block.
The read API has no projection watermark or completeness endpoint, so a
negative eligibility response is only the projection's observed result; it
does not prove that the projection was fresh or complete.

## Invitation API used by the demo

The provider-side invitation command is:

```http
POST /api/booking-orchestration/invite-carer
Content-Type: application/json

{
  "bookingId": "<booking UUID>",
  "carerId": "<eligible synthetic carer UUID>",
  "invitedBy": "phase0-provider"
}
```

The professional accepts with:

```http
POST /api/booking-orchestration/accept-invitation
Content-Type: application/json

{
  "bookingId": "<booking UUID>",
  "carerId": "<invited synthetic carer UUID>",
  "bookedBy": "phase0-professional",
  "startTime": "<booking start time>",
  "endTime": "<booking end time>"
}
```

The booking service owns the pending invitation state (`INVITED`) and publishes
a `BookingInvited` event. Only the invited carer may accept it. The legacy
direct booking command remains available for compatibility. If a command
returns an unconfirmed outcome, query the authoritative booking and carer
write APIs before retrying.

## Limits

- Eligibility is mock-only: grade and required-qualification matching,
  deterministic name-based distance, and simplified visa-status rules. It is
  not credential verification, a legal decision or a production eligibility
  policy. Read projections are advisory and may lag; the invitation endpoint
  does not enforce the eligibility result.
- The slice supports one pending invite per booking; no expiry, decline,
  notifications, user authentication or authorization are implemented.
- Booking and availability are separate service writes. They are not one
  durable transaction; compensation can fail, retries can leave an unknown
  outcome, and this slice has no reconciliation or reliable event outbox.
- All booking-event consumers must understand `BookingInvited` before an
  invitation is produced; mixed-version deployments are not supported by this
  demo.
- Concurrent invitations or acceptance races are not made safe by this demo.
  Do not use it with real people, shared data, external network access or
  staffing decisions.

Before any real-user or externally reachable use, meet the Phase 1 pilot safety
gate in `ROADMAP.md`, including authorization, secure operations, authoritative
eligibility and availability checks, concurrency control, durable event
delivery, recovery and operational evidence.
