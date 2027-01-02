# Synthetic Data Generation & Local Verification Guide (`#114`)

Sanitas uses **synthetic data only** in local development, demos, and automated tests. The legacy repo-root scripts (`generate-test-data.py`, `generate-test-data.sh`, `generate-test-data-simple.sh`, `validate-test-data.py`) have been replaced by a single stdlib-only, deterministic, strictly loopback-only, auth-aware Python 3 CLI:

- **`scripts/generate-synthetic-data.py`** — Deterministic synthetic dataset & scenario runner (Python 3 standard library only; no `pip install` or `requests` required).
- **`scripts/test_generate_synthetic_data.py`** — Unit tests covering seed determinism, loopback safety, Ofcom phone range, email uniqueness, UTC shift-window consistency, miles Haversine geometry, fail-closed status handling, and absence of `internal:*` scopes.
- **`scripts/verify-phase0-e2e.py`** — Minimal repeatable end-to-end verification script against a running local stack (including `dev-auth-server`).

---

## Safety Guarantees

- **Strictly loopback-only:** Every target URL must be plain `http://` targeting `127.0.0.1`, `localhost`, or `[::1]` with an explicit port. Proxies and HTTP redirects are disabled.
- **Auth-aware without privilege bypass:** Mints scoped synthetic user JWTs (`ORG_ADMIN`, `FACILITY_MANAGER`, `CARER`) via `dev-auth-server` (`POST http://127.0.0.1:8009/dev/tokens`). Never requests or embeds `internal:*` scopes; all assignments and pullouts go through `booking-orchestration-service`.
- **Synthetic identities & repeatability:** Emails use `@example.test` (`synth-s<seed>-r<run_id>-o<org>-c<idx>@example.test`), and each live run auto-generates a unique `--run-id` (overrideable with `--run-id <tag>`) so re-running the same `--seed` never collides on unique emails or `Idempotency-Key` records. Phone numbers stay strictly within the UK Ofcom drama range (`+44 7700 900000`–`+44 7700 900999`).
- **Non-destructive & fail-closed:** Never drops schemas or flushes Redis. Treats HTTP status `0`, connection errors, timeouts, unexpected statuses, and verification timeouts/mismatches as hard failures (exits non-zero without printing bearer tokens).

---

## Quick Start

### 1. Start the local stack (including `dev-auth-server`)
```bash
./start.sh
```
`start.sh` launches `dev-auth-server` on `http://127.0.0.1:8009` with `--spring.profiles.active=local` before starting the 6 platform services (`8001`–`8006`, including `invitation-service`).

### 2. Preview the deterministic plan (`--dry-run`)
```bash
python3 scripts/generate-synthetic-data.py --seed 42 --dry-run
```

### 3. Generate synthetic data, run all scenarios, and verify projections
```bash
python3 scripts/generate-synthetic-data.py \
  --seed 42 \
  --organisations 2 \
  --facilities-per-org 2 \
  --carers 40 \
  --bookings 100 \
  --assigned 30 \
  --verify \
  --poll-timeout-seconds 30 \
  --yes \
  --output /tmp/sanitas-manifest.json
```

These numbers are the defaults, as totals over both organisations. Six of the 30 booked shifts come from the fixed
scenarios. For the others the script picks a carer from the same organisation who has the grade and qualifications, lives
close enough and has 11 hours of rest between shifts. Without `--assigned`, 30% of `--bookings` get a carer. The
option needs the `assignments` scenario. If too few carers fit, it books fewer and says so; raise `--carers` then. The
most it creates in one run is 200 carers and 400 shifts. Every run adds new data and keeps what was there.
`--verify` waits up to 30 seconds. After several very large runs in a row the lists of matching shifts can still be
filling by then, so give it longer with `--poll-timeout-seconds`.

### 4. Run focused scenarios
```bash
# Carers and open shifts only, nobody booked
python3 scripts/generate-synthetic-data.py --seed 42 --scenario baseline --verify --yes

# Baseline + orchestrated assignments + lifecycle (pullout, cancel OPEN/BOOKED, worked hours + complete on a past shift)
python3 scripts/generate-synthetic-data.py --seed 42 --scenario assignments --scenario lifecycle --yes

# Include edge-cases (back-to-back shifts, overlap 409, suspended carer 409)
python3 scripts/generate-synthetic-data.py --seed 42 --scenario edge-cases --verify --yes

# One shift in every stage that the other scenarios don't leave behind
python3 scripts/generate-synthetic-data.py --seed 42 --scenario snapshot --yes --output /tmp/sanitas-manifest.json
```

### 5. Shifts in every stage (`snapshot`)
This scenario is part of a default run. It puts 14 shifts of organisation 1 in a stage you would otherwise have to
create by hand, and prints each with its date, the manager and the carers to sign in as. The manifest has the same list
under `stages`.

- **Past shifts:** nobody was booked; no hours sent yet; hours waiting for approval.
- **Invitations:** waiting, declined, withdrawn, and one that expires in 16 minutes.
- **Requests in facility 1**, which holds a shift for the first carer: held, held for only 16 minutes, declined,
  withdrawn, and closed because the pay was lowered.
- **Requests in facility 2**, where carers apply: three carers waiting, and two applicants of whom one was chosen.

The request stages need `SHIFT_REQUESTS_ENABLED=true` for `booking-service`. Without it the script leaves them out, says
so, and books one shift fewer. Nothing is written to a database directly, so an expired request or invitation can't be
there at once: 15 minutes is the shortest time the services accept. The scenario sets how the two facilities work and
leaves their other settings alone. It needs at least 20 carers, 40 shifts and 2 facilities per organisation; a smaller
default run leaves it out.

---

## Built-In UK Miles Geometry & Positive-Control Cohort

`Org 0` always creates a deterministic 5-carer control cohort paired with 4 `OPEN` control shifts exercising every **D-17** axis (`RM-26` / `#54`) and **RM-23** (`#36`) semantics:

| Control Carer | Location / Radius | Verified Behaviour (`--verify`) |
|---|---|---|
| `ctrl_rn_primary` | London Central (`50` mi) | Matches London RN (`~0.2` mi) and Watford RN (`~15.1` mi); excluded from Oxford RN (`~51.2` mi > `50` mi platform catchment) and London HCA |
| `ctrl_rn_narrow_radius` | London Central (`10` mi) | Matches London RN (positive control); soft-excluded from Watford RN (`~15.1` mi > `10` mi carer preference) |
| `ctrl_hca` | London Central (`50` mi) | Matches London HCA (positive control); excluded from all RN shifts |
| `ctrl_oxford_rn` | Oxford (`50` mi) | Matches Oxford RN overnight shift (positive control); hard-excluded from London shifts (`~51.4` mi > `50` mi platform catchment) |
| `ctrl_visa_ineligible` | London Central (`VISA_REQUIRED` -> `NONE`) | Projected `CarerData` returns `200 OK` empty page (`totalElements: 0`), while an unknown UUID returns `404 Not Found` |

Distances are approximate: carer coordinates are rounded to 2 decimal places in events, so a carer and a shift at the same site are not exactly `0.0` miles apart.

---

## Automated Unit Tests & E2E Check

```bash
# Stdlib unit tests (no running stack required)
python3 -m unittest scripts/test_generate_synthetic_data.py scripts/test_check_stack_security.py -v

# Minimal live-stack E2E verification (requires ./start.sh)
python3 scripts/verify-phase0-e2e.py --poll-timeout-seconds 30
```
