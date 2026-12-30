---
name: sanitas-web
description: Use when changing or testing the Sanitas web app in web/, including screens, wording, API calls from the browser, components and accessibility.
---

# Web app

Read [web/README.md](../../../web/README.md) first: it lists what works, how
problems are reported and the known limitations. Update it when they change.

`web/` is one React, TypeScript and Vite app with a side for care home managers
(desktop first) and one for carers (phone first). It is for local use only.

## Where things are

- `src/api`: requests, endpoints and types. `src/lib`: loading, actions, times.
- `src/components/ui.tsx`: shared parts and the wording for each `reasonCode`.
- `src/carer`, `src/manager`: the screens. `src/test/support.tsx`: fake people,
  shifts and API for tests.

## Rules

- **The services decide, the app explains.** Never work out eligibility,
  permissions or limits in the browser. Hiding a button is a courtesy, not a
  safeguard.
- **Never claim what isn't known.** A change without a readable answer, a `504`,
  a `500` or `outcome=UNKNOWN` is shown as "We don't know if that worked", and
  the page then loads what the services say now.
- **Make changes through `useAction`.** It blocks double clicks and reuses the
  idempotency key only when no readable answer came back. Don't retry a change
  automatically, and don't show a result before the service confirms it.
- **Load through `useLoad` and `Load`.** They ignore late answers and never show
  old values as current. After a change, reload every list it affects, also when
  the person is on a later page.
- **Keep three things apart:** 404 "not ready yet", an empty list, and 503
  "unavailable". Matching lists can be behind; say so.
- **Approve only what is on screen.** Send the values the person saw, so a later
  correction is refused and not approved unseen.
- **Times** are UTC in the API. Format them only with `src/lib/time.ts`, and
  test night shifts and clock changes.
- **Personal data:** none in web addresses, browser storage or logs.

## Wording

Use everyday words. Say what happened, what it means and what to do next.
Buttons say what they do. Never show codes, IDs or internal names when a word
exists. A new `reasonCode` needs wording for the manager and for the carer.

## Look and accessibility

- The owner chose Mantine as the component library (#140). It isn't installed
  yet: until that work starts, follow `styles.css` and don't add another one.
- Target WCAG 2.2 AA. Label every field, keep everything usable by keyboard,
  announce results to screen readers and never use colour alone.

## Check a change

```bash
cd web
npm ci --ignore-scripts
npm run typecheck
npm test
npm run build
```

Test the refusals and unknown outcomes, not only the main path. Mocked tests
can't show that the services agree, so also try the change against the
[local stack](../sanitas-local-stack/SKILL.md), as a manager and as a carer,
and say in the pull request what you tried. Ask before adding a dependency.
