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

## Scope and CI speed

- Look up the current phase in `README.md` and `ROADMAP.md`, and match security
  controls and CI gates to it.
- Keep pull-request checks fast, deterministic and free of containers: build,
  tests, wrapper integrity, localhost-only bindings, pinned images and dependency
  advisories. Keep test and CI setups lightweight; `dev-auth-server` stays the
  local sign-in until the Pre-Pilot Hardening Gate.
- Don't add slow, flaky or high-maintenance production gates to pull requests,
  such as blocking on vulnerabilities in third-party development images. Image
  scans run weekly as advice.
- When a review finds a valid production gap outside the current phase, record it
  in the Pre-Pilot Hardening Gate (milestone 22) or Phase 9 backlog instead of
  growing the pull request. Real regressions caused by the change are still fixed
  in it.

## Where decisions live

- Decided product rules: `ROADMAP.md` (`D-xx` and resolved `Q-xx`) and the ADRs.
- Planned work: GitHub issues and milestones. Many issues hold assumptions marked
  **TODO**; those aren't decisions until the owner confirms them.
- When the owner decides something in a conversation, record it in the issue, with
  the owner's agreement to post. Other agents can't read your private memory, your
  chat or files that aren't in Git.
- If a decision, an issue and the code disagree, say so and ask.

## Claim before you build

So that two agents never build the same thing:

1. Look first: `gh pr list --state open` and the issue's comments. If someone has
   it, or an open pull request changes the same files, tell the owner.
2. When the owner has given you the issue, claim it with a **draft pull request**
   before writing code: a branch from the latest `origin/main`, an empty commit
   (`git commit --allow-empty -m "claim: #<issue>"`), and a title that says what a
   person will notice, ending in `(#<issue>)`. Being given an issue to build
   includes permission for this draft and for pushing to its branch.
3. If two drafts claim one issue, the lower number wins. Close yours.
4. Mark it ready only when it is. A draft that has stopped moving is a question for
   the owner, not something to take over.

## Parallel work

- Usual way of working: one agent implements in its own worktree and branch,
  another reviews the pull request with the `review-pr` skill, and the owner
  merges. Apart from the claim above, commit, push, post and open pull requests
  only when the owner asks.
- After another pull request is merged, update your branch from `main` and run
  the checks again before asking for a merge.
- Assign independent units with clear file ownership, boundaries, dependencies,
  expected tests and handoff. The coordinator reviews each result and integrates
  it; a dispatched task is not a completed result.
- Changes to the same file, a shared event or API contract and its consumers,
  or a fix and its dependent validation are coordinated in sequence.
- Use separate worktrees and isolated test resources when available. Before
  starting services, verify ports, container names, databases, topics, consumer
  groups and cleanup scope. See
  [sanitas-local-stack](../sanitas-local-stack/SKILL.md): only one stack can run
  per machine.
- Do not overwrite another agent's work, reset a shared checkout, or start a
  conflicting build or cleanup on a shared machine.

## Documentation

Update documentation in the same change as the behavior: `API_SUMMARY.md` for
contracts, `web/README.md` for screens, `ROADMAP.md` for status, and the relevant
skill. Mark an item `DONE` only when all of it works. Docs that claim more than
the code does have been a repeated review finding.

## Evidence

For observable behavior, include a minimal synthetic scenario, expected and
actual outcomes, and relevant test results. Redact personal data, secrets and
unnecessary identifiers. Record compatibility, migration and rollback impact
when applicable.
