---
description: Adversarial read-only code review of the current branch (or PR) against Sanitas rules and skills
argument-hint: "[optional base ref or PR number, defaults to main...HEAD]"
allowed-tools: Read, Grep, Glob, Bash(git status:*), Bash(git diff:*), Bash(git log:*), Bash(git branch:*), Bash(gh pr view:*), Bash(gh issue view:*)
---

Perform a thorough, **read-only** adversarial code review of the changes on the current branch (do **not** edit any files).

## 1. Gather Context
1. Inspect the branch and commits:
   - Run `git status --short --branch` and `git log --oneline main..HEAD`.
   - If `$ARGUMENTS` is provided (e.g., a base ref or PR number), inspect that target; otherwise diff `git diff main...HEAD`.
   - If a PR or linked GitHub issue numbers (`#...`) appear in commits/PR description, run `gh issue view <num>` to verify acceptance criteria.
2. Read the relevant skills from `.github/skills/` for the areas touched:
   - `sanitas-architecture/SKILL.md` (service boundaries, domain rules, contracts)
   - `sanitas-events-projections/SKILL.md` (Kafka events, Redis projections, Jackson 3, replay/rollout)
   - `sanitas-security-operations/SKILL.md` (PII, logs, Flyway migrations, mixed-version cutover, lock timeouts)
   - `sanitas-testing/SKILL.md` (test realism, determinism, negative/boundary paths)
   - `sanitas-contributing/SKILL.md` (scope, docs, handoff)
3. Read full surrounding context of every modified/added file before judging — do not review diff hunks in isolation.

## 2. Review Checklist (Focus on Real Bugs & Risks)
- **Domain invariants & state machines:** Missing guards, invalid transitions, TOCTOU windows, silent drops, unknown-outcome masking.
- **Concurrency & persistence:** Optimistic/pessimistic locking gaps, Hibernate 7 / JPA pitfalls (`@Version` + pre-generated UUIDs, `@ElementCollection` mutability, flush-before-Kafka), Flyway migration safety (H2 vs. PostgreSQL, vendor locations, mixed-version cutover, bounded lock/statement timeouts).
- **Events & projections:** Missing events or `spring.json.type.mapping` entries, Jackson 3 round-trip or `null` handling, consumer-first rollout hazards, `CarerData` / `BOOKED` shift loss, completed/cancelled shift resurrection, overlap checks.
- **API contracts & error handling:** Validation gaps, RFC 9457 `ProblemDetail` mapping (400/404/409/500/503), leaking internal SQL/constraint details or PII in responses/logs, backwards compatibility.
- **Tests & docs:** Flaky sleeps or non-deterministic concurrency tests, missing negative/boundary cases, fixtures drifting from real DTO contracts, `ROADMAP.md` / `API_SUMMARY.md` / `README.md` accuracy and explicit links for any deferred split scope.

## 3. Output Format
Start with a 2-3 sentence **Overall Verdict** (`Approve`, `Approve with minor notes`, or `Changes recommended`).

Then list **numbered findings**, sorted by severity (`HIGH`, `MEDIUM`, `LOW`):

```markdown
### #1 [HIGH] <Short title> — `path/to/File.java:<line>`
- **Problem:** Concrete failure scenario or bug.
- **Recommended fix:** Specific, minimal change (and test to add).
- **Scope check:** Fix in this PR, or defer if already tracked by an existing roadmap issue.
```

Skip style nits and praise. Only report actionable findings backed by the actual code you read.
