---
name: review-pr
description: Adversarial read-only code review of the current branch (or a pull request) against Sanitas rules and skills. Use when asked to review a branch or pull request in this repository.
argument-hint: "[optional base ref or PR number, defaults to main...HEAD]"
allowed-tools: Read, Grep, Glob, Bash(git status:*), Bash(git diff:*), Bash(git log:*), Bash(git branch:*), Bash(gh pr view:*), Bash(gh pr diff:*), Bash(gh issue view:*)
---

Perform a thorough, **read-only** adversarial code review (do **not** edit any files).

**Target:** $ARGUMENTS

If no target is given above, use the pull request or branch the person named, or
else the changes on the current branch (`git diff main...HEAD`).

## 1. Gather context

1. Inspect the target and its commits, starting with `git status --short --branch`
   and `git log --oneline main..HEAD`, or `gh pr view` and `gh pr diff` for a
   pull request. Note the commit you reviewed.
2. Read the linked issues (`gh issue view <number>`) and check the acceptance
   criteria one by one.
3. Read the skills for the areas touched, as listed in
   [AGENTS.md](../../../AGENTS.md).
4. Read the full files around every change. Don't review diff hunks in isolation.

## 2. Look for real bugs and risks

- **Rules and states:** missing guards, invalid transitions, a check that is out
  of date by the time it is used, silent drops, hidden unknown outcomes.
- **Timing across services:** go through "Traps we have already hit" in
  [sanitas-events-projections](../sanitas-events-projections/SKILL.md) for any
  change that books, releases, invites, cancels, deletes or handles events.
- **Persistence:** locking gaps, Hibernate 7 pitfalls (`@Version` with
  pre-generated UUIDs, mutable `@ElementCollection`, flush before Kafka), Flyway
  safety (H2 against PostgreSQL, mixed versions, lock and statement timeouts).
- **Events and projections:** missing events or `spring.json.type.mapping`
  entries, Jackson 3 round trips and `null`, consumer-first rollout, lost or
  resurrected shifts.
- **API contracts:** validation gaps, RFC 9457 `ProblemDetail` mapping
  (400/404/409/500/503), leaked SQL details or personal data, compatibility.
- **Access:** who can call it for another organisation, home or carer, and
  whether that is checked before anything is changed.
- **Web app:** the rules in [sanitas-web](../sanitas-web/SKILL.md).
- **Changed tests:** compare every edited or removed expectation with the reason
  given in the pull request. No reason is a finding. So is a new entry on a list in
  `scripts/check-project-rules.py` that nobody explained.
- **Tests and docs:** tests that expect the wrong result or only simulate a
  conflict with mocks, fixed sleeps, fixtures that differ from the real
  contracts, and docs or `ROADMAP.md` entries that claim more than the code does.

When a local stack is available and yours to use, reproduce the serious findings
on synthetic data, outside the reviewed checkout. Say which findings you
reproduced and which come from reading the code.

## 3. Report

Start with an **overall verdict** in 2 or 3 sentences: `Approve`, `Approve with
minor notes` or `Changes recommended`. Then list the findings, most severe first:

```markdown
### Finding 1 [HIGH] <Short title>: `path/to/File.java:<line>`
- **Problem:** what goes wrong, and when.
- **Recommended fix:** a specific, small change, and the test to add.
- **Scope:** fix in this pull request, or defer to a named existing issue.
```

- Write "Finding 1", not "#1": GitHub turns "#1" into a link to issue 1.
- Skip style nits and praise. Report only what the code you read supports.
- Say what you didn't check.
- Show the review to the person first. Post it only when they ask.
- In a re-review, go through the earlier findings one by one, then look for
  problems the fixes introduced.
