# Eligibility Explorer: UI Specification

## 1. Purpose

Build a simple web UI that demonstrates why this platform separates its write and read models. A user can explore hundreds of carers and bookings, see the precomputed eligibility relationship from either direction, and change the underlying facts to observe how the read projections respond.

The demo must use the real services in its live mode. It must not calculate eligibility in the browser or present simulated results as live results.

### Core idea

- The write side owns carer and booking records and processes changes and assignments.
- The read side holds two derived views: eligible shifts for each carer and eligible carers for each booking.
- Selecting a record retrieves its precomputed projection by ID. The expected lookup of the projection key is O(1), independent of the total population; reading and displaying the result still depends on its size.
- A change on either side can affect many relationships. Projection maintenance happens asynchronously, so a saved write and the corresponding read view may temporarily disagree.

The UI should make that separation visible through interaction and status, not by requiring the user to understand Kafka or Redis before using it.

## 2. Scope

### In scope

1. Display hundreds of carers and bookings in a split-screen explorer.
2. Select a carer to highlight eligible bookings, and select a booking to highlight eligible carers.
3. Open a small editor for the selected carer or booking and submit supported changes.
4. With a carer selected, choose an eligible open booking and confirm an assignment.
5. Show write progress, projection freshness where verifiable, changed highlights, and errors.
6. Provide repeatable demonstration data and acceptance scenarios.

### Out of scope

- A production scheduling application, patient records, rostering, payroll, or an administrative dashboard.
- Creating and deleting individual carers or bookings through the explorer.
- Removing carers from bookings or cancelling bookings in the initial demo.
- Arbitrary rule building, a fixed list of healthcare policies, or browser-side eligibility decisions.
- Claiming production-grade transactional guarantees, real geographical distances, or validated legal rules.

## 3. Screen and visual structure

The first screen is the working explorer, not a landing page. Use a restrained, information-dense operational design.

```text
+--------------------------------+--------------------------------+
| CARERS                  Search | BOOKINGS                 Search |
| 300 total                      | 1,000 total                    |
|                                |                                |
| [MA] [JD] [SK] [AR] [LT] ...   | [DAY] [NGT] [DAY] [LATE] ...  |
| [NP] [BW] [CH] [DR] [SE] ...   | [NGT] [DAY] [LATE] [DAY] ...  |
|                                |                                |
| Selected: Maya Ali             | 24 eligible / 1,000 bookings  |
+--------------------------------+--------------------------------+
| Write status: Saved    |    Read projection: Awaiting update     |
+-----------------------------------------------------------------+
```

This wireframe conveys hierarchy, not final styling or exact copy.

### Carer panel

- Show a compact, stable-size tile for each carer. Use initials as the main visual identifier.
- Search by name and, where useful, grade or location. Search affects visibility, not eligibility.
- Show the full name and relevant details on focus, hover, or in the editor; initials need not be unique.
- Show distinct selected, matching, non-matching, and loading states. Do not rely on color alone.

### Booking panel

- Show a compact, stable-size tile for each booking, using a short shift or time label.
- Make the booking date, time, location, grade, and status available on focus, hover, or in the editor. Do not assume a facility name exists.
- Search or filter by useful identifying details such as date, location, grade, and status. Filters affect visibility, not eligibility.
- Clearly distinguish open, booked, cancelled, matching, selected, and pending states. Status must come from the authoritative booking data, not be inferred solely from an eligibility list.

### Density and responsiveness

- Support at least 300 carers and 1,000 bookings in the demonstration data without making the whole screen grow indefinitely. Both panels scroll independently.
- Avoid layout shifts as labels, selection, counts, or status change. Use virtualization if needed for responsiveness.
- On smaller screens, retain access to both panels through a usable stacked or tabbed layout, while preserving the selection and match count. Assignment must remain possible.
- Search, scrolling, and selection must remain usable with keyboard and touch.

## 4. Selection and editing

At most one record is the active selection: either a carer or a booking. The opposite panel displays its matches. A selected record remains selected after its editor is closed, until another record is selected or selection is cleared.

### 4.1 Select a carer

1. The user selects a carer tile.
2. Mark that carer selected and open a small carer editor.
3. Request that carer's eligible-shifts projection from the read API.
4. Highlight matching booking IDs in the booking panel. Show the total number of matches and, when filters are active, how many are currently visible.
5. The user can close or save the editor without losing the carer selection. They can then choose a highlighted, open booking to request assignment.

Use a non-blocking popover or side sheet for the editor so the two-panel workflow remains practical. If implemented as a blocking modal, it must be closable before interacting with the opposite panel, and closing it must retain the selection.

While a projection request is loading, show an explicit loading state. Do not treat all bookings as ineligible until the request succeeds. If the selection changes before a response arrives, ignore that obsolete response.

### 4.2 Select a booking

1. With no carer selected, the user selects a booking tile.
2. Mark that booking selected and open its editor.
3. Request the booking's eligible-carers projection from the read API.
4. Highlight matching carer IDs and show the total and visible counts.

Selecting a carer in this mode changes the active selection to that carer; it does not assign the carer. Assignment is available only through the carer-first flow.

### 4.3 Resolve selection versus assignment

When a carer is selected, clicking an eligible, open booking initiates the confirmation flow in section 5. Clicking a non-eligible or non-open booking must not assign it. Provide a separate, clearly labelled edit control on each booking tile so a user can switch to booking selection and editing without accidentally initiating an assignment. The edit control must work independently of the tile's assignment action.

Provide an explicit way to clear selection. Clearing selection removes relationship highlights but does not change any records.

### 4.4 Carer editor

Show the selected carer's full name and supported editable matching inputs:

- Location.
- Grade.
- Qualifications as a complete list; additions and removals must preserve the rest of the list.
- Maximum travel distance and visa status, if included in the demo.

Include Save and Cancel. Validate required values and non-negative distance before sending a request. Send only fields the user changed. No changes should result in no write request. Handle a failed save without discarding the user's edits.

After a successful save, keep the current selection and show that the write succeeded separately from whether the projection has caught up. Refresh the relevant projection according to section 6.

### 4.5 Booking editor

Show the selected booking's identity, date and time, status, and supported editable matching inputs:

- Location.
- Grade.
- Required qualifications as a complete list.

Include Save and Cancel, validation, changed-fields-only updates, and the same write/projection states as the carer editor. The current write service does not implement booking time changes. Show time as read-only unless that backend capability and corresponding projection maintenance are implemented and tested.

Other requirements, such as a patient-specific preference, are examples of possible future eligibility inputs, not fields or rules implemented by this demo. Avoid hard-coding the architecture around a particular qualification or protected characteristic.

## 5. Booking a shift

### Preconditions

- A carer is the active selection.
- A projection request has completed successfully and includes the chosen booking.
- The booking is shown as open based on authoritative booking data.
- The carer and booking details can be shown to the user before confirmation.

These are UI preconditions, not a substitute for server-side validation. A read projection can be stale by the time the command is processed.

### Flow

1. The user clicks an eligible, open booking while a carer is selected.
2. Show a confirmation containing the carer's name and the booking's date, start and end times, location, and grade.
3. On confirmation, submit an assignment request to the orchestration service. Use the booking's authoritative time window; do not allow the user to invent a different window for the assignment.
4. Disable duplicate submission while the request is in flight. Show a pending state.
5. On confirmed success, report that the write-side assignment succeeded. Refresh authoritative booking status and then refresh the relevant projections. Do not claim projection completion until it can be verified.
6. Once the projections are confirmed updated, reflect the assigned booking and the carer's remaining eligibility. Overlapping open shifts should no longer highlight for that carer.

On an explicit rejection, leave the selection intact, show an actionable error, and refresh the booking and eligibility data. If a timeout or transport failure leaves the outcome unknown, do not claim failure or retry automatically: reconcile with authoritative booking data first. If the result is still ambiguous, clearly report that the status could not be confirmed.

The assignment endpoint currently trusts the time window supplied by the caller and does not provide complete eligibility or concurrency guarantees. A credible live demo requires the backend to validate the booking's authoritative time window and enforce the relevant invariants. The UI must not bypass orchestration by calling the booking service's direct assignment endpoint.

## 6. Projection freshness and activity

The demonstration should expose the difference between a successful write and an updated read view.

### Required states

| State | Meaning | UI behavior |
| --- | --- | --- |
| Loading | Initial projection request is in progress | Show loading; do not label missing matches ineligible |
| Write pending | A save or assignment has been submitted | Disable duplicate submission; retain context |
| Write succeeded | The authoritative service accepted the change | Report success without claiming the projection is current |
| Projection pending | The write succeeded but completion is not yet verified | Keep prior results visibly marked stale, or hide highlights until verified |
| Projection updated | Completion for this change has been verified | Refresh highlights and show before/after match counts |
| Projection unconfirmed | Tracking is unavailable, delayed, or fails | Say the read model may still be stale; allow manual refresh |
| Write rejected or outcome unknown | The write failed or its result cannot be established | Explain the outcome and avoid asserting success |

Empty results are different from loading and errors. The current read API returns an empty list both for a missing projection and for a genuinely empty result; until the backend exposes freshness or existence metadata, the UI must not confidently distinguish those cases.

### Completion signal

The existing APIs do not expose a projection version, correlation ID, processing acknowledgement, or live update stream. A timer, a successful GET, or a changed count cannot prove that a particular write has been fully projected. A write can be a no-op, or the number of matches can remain unchanged while their identities change.

For verified live status, add a backend contract that correlates a write with a projection revision or operation ID and acknowledges completion only after all relevant projection updates succeed. Expose that status through polling or a server-sent event stream. Define how retries, duplicate events, failed processing, concurrent writes, and no-op updates are represented. Until this contract exists, use the `Projection unconfirmed` state; a manual refresh may display a newer snapshot but must not be labelled proof of completion.

An optional compact activity strip can display verified milestones such as write accepted and projection updated. Do not fabricate Kafka events, processing durations, or intermediate milestones.

## 7. Data and API integration

### Existing endpoints

| Purpose | Endpoint | Notes |
| --- | --- | --- |
| List carers | `GET /api/carers` on carer service | Authoritative records for tiles and editors |
| List bookings | `GET /api/bookings` on booking service | Authoritative records, including status and time |
| Carer to shifts | `GET /api/read/carer/{carerId}/eligible-shifts` | Read projection; use booking IDs for highlights |
| Booking to carers | `GET /api/read/shift/{bookingId}/eligible-carers` | Read projection; use carer IDs for highlights |
| Update carer | `PUT /api/carers/{carerId}` | Body contains `updates` and `updateReason` |
| Update booking | `PUT /api/bookings/{bookingId}` | Body contains `updates` and `modificationReason` |
| Assign carer | `POST /api/booking-orchestration/assign-carer` | Requires booking ID, carer ID, booked-by value, start time, and end time |

Example carer update:

```json
{
  "updates": {
    "location": "Bristol",
    "qualifications": ["BLS", "Paediatric Care"]
  },
  "updateReason": "Eligibility explorer demo"
}
```

Example booking update:

```json
{
  "updates": {
    "requiredQualifications": ["BLS", "Paediatric Care"]
  },
  "modificationReason": "Eligibility explorer demo"
}
```

Example assignment, using the authoritative booking's time window:

```json
{
  "bookingId": "00000000-0000-0000-0000-000000000001",
  "carerId": "00000000-0000-0000-0000-000000000002",
  "bookedBy": "Eligibility explorer demo",
  "startTime": "2027-01-15T09:00:00Z",
  "endTime": "2027-01-15T17:00:00Z"
}
```

Use configurable service URLs or a same-origin development proxy. Browser access must be configured explicitly; do not assume CORS is already enabled. Send only supported update fields and preserve the API's request shape. Do not use the individual eligibility-check endpoint for every visible tile: fetch the selected record's projection once and match returned IDs locally.

The list endpoints currently return all records, so loading a large dataset has a cost independent of projection-key lookup. Pagination or server-side search can be introduced if scale requires it, without changing the relationship lookup model.

## 8. Demo data and scenarios

Use synthetic data only. Seed at least 300 carers and 1,000 bookings with varied grades, locations, qualifications, dates, and statuses. The population must include overlapping and non-overlapping open shifts, carers with shared initials, and records with zero and many matches. Existing generation scripts are a starting point, not proof that the projections are correct or ready.

Provide a deterministic, identifiable fixture subset for repeatable demonstrations:

1. **Carer gains a qualification:** a known open booking initially requires a qualification the selected carer lacks. Add it and verify that the relationship appears in both directions after confirmed projection processing.
2. **Carer changes location:** move a carer between two synthetic locations selected to produce a known change under the configured distance rule. Explain that the current distance rule is a placeholder, not a geographical service.
3. **Booking requirements change:** add a qualification requirement to an open booking and verify that affected carers are removed while still-qualified carers remain.
4. **Carer accepts a shift:** select a carer eligible for two overlapping open shifts and a third non-overlapping shift. Assign the first. After confirmed projection processing, the overlapping shift no longer matches that carer, while the non-overlapping shift remains eligible if all other rules permit it.
5. **No matches:** select a record known to have an existing, empty projection and show a distinct empty state.

Use known IDs or another stable way to locate fixture records. Document the seed, setup, expected changes, and verification of projection readiness. Do not silently delete or overwrite user data. Reset or reseeding must be explicitly initiated and scoped to an isolated demo environment.

If the live backend is unavailable, an optional simulated mode may use clearly labelled, separate synthetic data. It must never silently replace live responses or imply that simulated interactions exercised the services.

## 9. Reliability, errors, and safety

- Differentiate a service outage, a failed request, an empty result, and an unconfirmed projection. Preserve the last known results only when clearly marked stale.
- Do not infer eligibility from grade, location, or other displayed attributes in the browser.
- Do not claim the read model is authoritative for assignment. A server rejection due to stale eligibility must be handled gracefully.
- Do not expose real personal contact information in sample data, activity logs, URLs, or screenshots. Initials are not sufficient anonymization for real data.
- Configuration, authentication, and authorization appropriate to the deployment must be addressed before using real data. The prototype is not a production security boundary.
- The current implementation has known issues with projection source-data deletion on updates, expiry, event delivery, concurrency, and availability recalculation. Fix and test the relevant paths before presenting live outcomes as reliable.

## 10. Accessibility

- Every tile and action must have an accessible name with enough context to distinguish duplicate initials or similar shifts.
- Selection, matching, status, disabled state, and errors must be perceivable without color alone.
- Support keyboard navigation and visible focus. Editors and confirmation dialogs need labelled controls, sensible focus handling, Escape to close, and focus returned to the invoking control.
- Announce loading, write outcomes, projection status, and match counts to assistive technology without repeatedly interrupting the user.
- Maintain readable text and usable touch targets across supported viewports.

## 11. Acceptance criteria

1. With 300 carers and 1,000 bookings loaded, selecting a carer shows the matching bookings from that carer's read projection; selecting a booking shows the matching carers from the reverse projection.
2. The UI performs one projection lookup per active selection, not one eligibility API call per tile. The key lookup goal is expected O(1); response and rendering costs grow with the number of results.
3. Selecting either side opens its editor. Closing the editor preserves selection, and switching or clearing selection removes obsolete highlights. Delayed responses cannot overwrite a newer selection.
4. Search and filters do not alter eligibility. Counts distinguish all matches from those visible under the current filters.
5. Editing supported carer or booking fields sends the appropriate write request; unchanged fields are not submitted. A failed save retains the user's edits.
6. After a successful, correlated change, confirmed projection completion refreshes both the relevant highlights and counts. Without a completion contract, the UI reports the projection as unconfirmed rather than claiming success.
7. With a carer selected, only an eligible, open booking can initiate assignment; a confirmation is required. Booking-side selection alone never assigns a carer, and the booking edit control remains independently accessible.
8. A successful assignment uses orchestration, reports write success separately from projection freshness, and demonstrates removal of a known overlapping match after processing. An ambiguous timeout is reconciled rather than blindly retried.
9. The UI handles empty, loading, stale, unavailable, and error states distinctly, including the current API's inability to distinguish a missing projection from an empty one.
10. The fixture scenarios are repeatable in an isolated demo environment, and the interface remains usable with keyboard, touch, desktop, and mobile layouts.

## 12. Implementation dependencies and open decisions

### Required for a reliable live demo

- Correct and test projection recalculation for carer and booking updates, including preservation of source projections and both directions of the relationship.
- Correct and test booking, overlap, and later recalculation behavior; use authoritative booking status and availability when determining eligible matches.
- Establish durable event publication and a projection recovery strategy appropriate to the demo's reliability claims; do not present a dropped or expired projection as an empty match list.
- Enforce assignment concurrency, authoritative booking times, and other relevant invariants on the write side. Define behavior for partial failures and reconciliation.
- Add the projection correlation and freshness contract described in section 6, or explicitly limit the UI to unconfirmed freshness and manual refresh.
- Make demo startup, service connectivity, synthetic seeding, and projection readiness reproducible.

### Decisions for implementation

- Choose the UI framework, hosting approach, and development proxy based on the existing project and deployment needs.
- Decide whether projection completion is delivered by polling or server-sent events, and define the contract before designing the activity strip.
- Define the actor identity used for `bookedBy` and the security model for any environment beyond local synthetic data.
- Decide whether a labelled simulated mode is worthwhile; it must remain distinct from the live path.