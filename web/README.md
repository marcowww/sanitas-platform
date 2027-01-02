# Sanitas web UI

React, TypeScript and Vite. One app with two sides: shift management for care home managers (made for a desktop)
and shifts, invitations and hours for carers (made for a phone).

**Local development only.** Sign-in uses the `dev-auth-server`, where anyone can be anyone. Use synthetic data. The
services enforce who may do what; nothing in this app is a security boundary.

## Run it

You need Node 22.12 or later and the backend running (`./start.sh` in the repository root).

```bash
# In the repository root: create synthetic data and keep the list of IDs
python3 scripts/generate-synthetic-data.py --seed 42 --yes --output /tmp/sanitas-manifest.json

cd web
npm ci --ignore-scripts
npm run dev
```

Open http://127.0.0.1:5173, choose `/tmp/sanitas-manifest.json`, then pick who to sign in as. "Switch user" in the
header goes back to that page. Use a second browser tab to be a manager and a carer at the same time.

The dev server passes `/api` and `/dev/tokens` on to the services on `127.0.0.1`, so the services need no CORS setup.

```bash
npm test        # component and unit tests, no backend needed
npm run build   # type-check and production build
```

The production build has no sign-in yet: it needs the Keycloak work (#64).

## What works

| Manager | Carer |
|---|---|
| List shifts by status, add a shift | See booked and completed shifts |
| See matching carers with distance, book one | Submit or correct worked hours |
| Invite a matching carer, or anyone in the organisation | Give up a shift before it starts |
| See invitations and their status, withdraw one | Accept or decline an invitation |
| Approve hours, or change them with a reason | Browse open shifts by distance |
| See who waits for an answer, accept or decline them, or decline them to invite someone else | |
| Remove a carer, cancel a shift | Set how far they will travel |
| Choose how carers take shifts and the time limits, for a care home or the organisation | Take or apply for a shift, follow the request, withdraw it |

## How it reports problems

- **Unknown outcome.** If a change got no readable answer, or the service reports `outcome=UNKNOWN`, the page says it
  doesn't know whether the change was made and reloads what the services now say.
- **Trying again.** Booking, removing, inviting, withdrawing and answering an invitation send an `Idempotency-Key`. Repeating the same request after no
  answer reuses the key. After any answer the next attempt gets a new key.
- **Lists of matching carers and open shifts** come from read projections, which can lag. The page says so, and the
  services check the rules again on every booking and invitation. "Not ready yet" (404), "none" (empty) and
  "unavailable" (503) are shown as different things.
- **Hours.** Approving always sends the values on screen, so if the carer corrected them in the meantime the approval
  is refused, not applied to numbers the manager never saw.
- **Taking a shift.** The page asks the services whether the carer can take it, and sends the version of the shift that
  was on screen. It says what the service answered, and "booked" only once the care home has accepted. When the time to
  answer is up, it asks the service what happened.
- **Settings.** If someone else saved first, the save is refused, and the page says so and shows their settings.

## Known limitations

- Taking shifts is switched off in the services until #80 is finished, so carers see "Invitation only". The settings can already be saved, and the page says that they don't apply
  yet. Remove that message when the feature is switched on.
- A request shows the carer's role, needed qualifications and place. Distance, earlier shifts at the home and a new
  overlap aren't shown yet. Overlaps are checked when the manager accepts.
- When a carer doesn't meet the requirements of a shift, the services don't say which one is missing.
- A shift that is held for someone else, or to which someone was invited, looks the same to other carers: "isn't open
  right now".
- Changes on the settings page that aren't saved are lost without a warning when you leave it or pick another care home.
- An invitation closes a moment after its shift is filled or cancelled, so a carer can briefly still see it as waiting.
  Accepting it is refused. If the manager books the invited carer directly, it waits until the carer accepts or it expires.
- If accepting stops halfway (#9), the shift can show as booked while the carer keeps getting "We don't know if that
  worked". The manager can remove the carer, which opens the shift again.
- A shift added without a map position is matched only to carers whose location has the same name. Looking up a
  position from an address isn't supported.
- Facilities have no names yet (PF-01), so the app numbers them.
- Lists are in the order the service returns, newest added first. They can't be sorted by shift date yet.
- "Add a shift" has no idempotency key. After an unknown outcome the page asks the manager to check the list first.
- If the carer only adds a note while the manager is approving, the hours are approved and the manager may not have
  seen the note. If the times or break changed too, unedited hours are refused.
- No formal accessibility review has been done.
