---
name: sanitas-full-stop
description: Use when the owner asks to take a Sanitas issue or change all the way to a pull request that is ready for review, without checking in at each step. Never merges.
---

# Full stop: from an issue to a pull request ready for review

The owner isn't watching. You own the change until another agent can review it.
Then you stop.

Being asked for this covers pushing to your own branch, opening and updating its
pull request, and running the local stack if nobody else is using it. It doesn't
cover anything else in the rules in [AGENTS.md](../../../AGENTS.md) that needs the
owner.

## Never

- Merge, turn on auto-merge, push to `main`, or ask another agent to.
- Approve or review your own pull request as if you were the reviewer.
- Decide an open product or safety question yourself, including a **TODO** in an
  issue. Stop there and ask.

## Steps

1. **Understand.** Read the issue, its links and the skills for the area. Write
   down the acceptance criteria. If an open question changes the result, ask now.
2. **Claim** it with a draft pull request, as in
   [sanitas-contributing](../sanitas-contributing/SKILL.md).
3. **Build** the smallest change that meets the criteria, with its tests and docs.
4. **Prove** it with results you saw yourself. For a bug: failing before, passing
   after. For behavior across services or a screen: try it on the
   [local stack](../sanitas-local-stack/SKILL.md) with synthetic data.
5. **Check** everything: `python3 scripts/check-project-rules.py`, the full build,
   and the web checks if `web/` changed. See
   [sanitas-testing](../sanitas-testing/SKILL.md).
6. **Review your own diff** against `origin/main` with the list in
   [review-pr](../review-pr/SKILL.md). Fix what you find. Remove what the goal
   doesn't need.
7. **Update the pull request:** what a person will notice, how you proved it,
   **Changed tests** if any, what you didn't check, and `Closes #<issue>` only when
   every criterion is met. Wait for the checks on the latest commit and fix real
   failures.
8. **Stop.** Mark it ready only when all of this is true for the latest commit:
   checks passed, no conflicts, every criterion met or its gap named.

## Report

Start with one of these, then the link, the proof, your choices and what is open:

- **Ready for review.** Say that it isn't merged.
- **Waiting for the owner:** the exact question.
- **Blocked:** what stops you, what you tried and what you need.
