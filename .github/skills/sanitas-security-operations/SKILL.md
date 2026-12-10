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
- The current `docker-compose.yml` uses fixed container names and host ports;
  separate Compose project names alone do not isolate concurrent agents.
- `scripts/cleanup-datastores.sh` drops database schemas and flushes Redis.
  Never run it as routine validation or against shared or unverified resources.
  A destructive reset requires explicit approval and confirmed disposable
  targets.
- Keep evidence minimal and redacted. Do not include real records or secrets in
  public artifacts, command output or agent handoffs.

## Phase-appropriate security boundaries

- Enforce **non-negotiable baseline hygiene** in every phase: synthetic data
  only in dev/test, no committed secrets or real PII, localhost-only bindings
  for local stacks, and human authorization before non-local or destructive
  actions.
- Defer **production-grade container and deployment hardening** (blocking
  third-party base-image CVE gates, SBOM/VEX workflows, runtime confinement,
  hardened/managed datastores, TLS/auth/secrets managers) to the **Phase 1
  Pilot Safety Gate** and **Phase 9 Hardening** backlog (`RM-14`–`RM-19`,
  `RM-32` / #65, `RM-35` / #67). Do not block Phase 0 PR pipelines on upstream
  local-dev container advisories or adversarial production threat models; log
  follow-up items in the backlog and follow
  [sanitas-contributing](../sanitas-contributing/SKILL.md).
