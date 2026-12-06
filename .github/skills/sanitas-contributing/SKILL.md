---
name: sanitas-contributing
description: Use when planning or implementing a Sanitas change, reviewing or handing off work, or coordinating parallel agents and human approvals.
---

# Contributing and agent coordination

Read [AGENTS.md](../../../AGENTS.md), the affected code, and the relevant
domain skills. Check `ROADMAP.md` if it is available; distinguish current
behavior from proposed features and unresolved decisions.

## Scope and approvals

1. Define the outcome, affected services, non-goals, dependencies and expected
   evidence. Check existing issues and changes when accessible. Report access
   limitations instead of assuming there is no related work.
2. Keep the change reviewable and protect unrelated work. If the task involves
   an unapproved business rule, incompatible contract or irreversible action,
   explain the decision and obtain the owner's approval before acting.
3. Implement and validate the scoped change. Report exact commands and their
   results, including checks that could not run. Never describe a draft,
   unmerged or unverified change as released.
4. Human approval is required for merges, releases, production access and
   destructive actions. Follow the owner's instructions for commits, pushes,
   pull requests and other external writes.

## Phase-appropriate scope and CI speed

- Match security controls and CI gates to the current roadmap phase (`ROADMAP.md`).
  Keep pull-request pipelines fast and deterministic so development is not
  hindered by premature production hardening.
- In **Phase 0 (local synthetic slice)**, enforce fast PR checks (build, tests,
  wrapper integrity, localhost-only bindings, pinned image tags/digests, Maven
  dependency advisories, and zero real PII/secrets).
- Do **not** add slow, flaky, or high-maintenance **production-grade security
  gates** to Phase 0 PR workflows (for example, blocking third-party local
  dev-container CVE gates requiring manual `.trivyignore` churn, or adversarial
  production host-confinement scanners). Run upstream image scans on a weekly
  advisory schedule instead.
- When a review surfaces valid production-grade security or operational gaps
  outside the current phase, **record them in the Phase 1 (Pilot Safety Gate) or
  Phase 9 (Hardening) backlog** (`RM-14`–`RM-19`, `RM-32` / #65, `RM-35` / #67)
  rather than expanding Phase 0 PR scope—while still fixing real functional
  regressions introduced by the PR itself.

## Parallel work

- Assign independent units with clear file ownership, boundaries, dependencies,
  expected tests and handoff. The coordinator reviews each result and integrates
  it; a dispatched task is not a completed result.
- Changes to the same file, a shared event or API contract and its consumers,
  or a fix and its dependent validation are coordinated in sequence.
- Use separate worktrees and isolated test resources when available. Before
  starting services, verify ports, container names, databases, topics, consumer
  groups and cleanup scope. The current Compose file uses fixed names and host
  ports; a different Compose project name alone is not isolation.
- Do not overwrite another agent's work, reset a shared checkout, or start a
  conflicting build or cleanup on a shared machine.

## Evidence

For observable behavior, include a minimal synthetic scenario, expected and
actual outcomes, and relevant test results. Redact personal data, secrets and
unnecessary identifiers. Record compatibility, migration and rollback impact
when applicable.
