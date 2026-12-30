---
name: sanitas-security-operations
description: Use when handling Sanitas personal data, credentials, logs, local test infrastructure, deployments or potentially destructive operations.
---

# Privacy and safe operations

Read [AGENTS.md](../../../AGENTS.md) and
[ADR 0001: Service Boundaries & Auth](../../../docs/adr/0001-service-boundaries-and-auth.md).
Treat carer and facility data, event
payloads, credentials and logs as potentially sensitive. Inspect the actual
target and authorization before any operation.

## Data and access

- Use synthetic records for tests and demonstrations. Do not copy real data
  into source, fixtures, logs, issues, agent prompts or external tools.
- Minimize data in events and projections, enforce authorization at the owning
  service, and assess retention and deletion across copies. Do not claim a
  feature is compliant or secure without evidence and appropriate review.
- Never print, commit or transmit secrets. If a credential may have been
  exposed, notify the owner and arrange rotation where applicable; removing it
  from the latest file alone does not remove it from history.
- Obtain human authorization before access to non-local environments, releases,
  deployments, merges or destructive operations. Confirm the destination,
  scope, impact and recovery plan; stop if they are unclear.

## Local and parallel environments

- Check running services and ownership before starting, stopping, seeding or
  resetting anything. Use isolated databases, Redis instances, Kafka topics
  and consumer groups for tests. Do not assume a local-looking host contains
  disposable data.
- Container names and host ports are fixed, so separate Compose project names
  alone do not isolate concurrent agents. Follow
  [sanitas-local-stack](../sanitas-local-stack/SKILL.md) to start and stop safely.
- `scripts/cleanup-datastores.sh` drops database schemas and flushes Redis.
  Never run it as routine validation or against shared or unverified resources.
  A destructive reset requires explicit approval and confirmed disposable
  targets.
- The repository is public. Issues, pull requests and comments are too.
- Keep evidence minimal and redacted. Do not include real records or secrets in
  public artifacts, command output or agent handoffs.

## What applies when

- **In every phase:** synthetic data only in development and tests, no committed
  secrets or real personal data, localhost-only bindings for local stacks, access
  checks in the owning service, and human authorization before non-local or
  destructive actions.
- **Before any real user:** the whole Pre-Pilot Hardening Gate (milestone 22),
  including real sign-in, TLS, reliable events, recoverable bookings, retention
  and erasure.
- **Not in pull-request checks:** production container and deployment hardening,
  such as blocking base-image vulnerability gates, SBOM/VEX workflows and runtime
  confinement. Record these in milestone 22 or Phase 9 and follow
  [sanitas-contributing](../sanitas-contributing/SKILL.md).
