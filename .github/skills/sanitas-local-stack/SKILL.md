---
name: sanitas-local-stack
description: Use when starting, using, filling with test data or stopping the Sanitas services, databases and web app on a developer machine.
---

# Local stack

Everything runs on `127.0.0.1` with synthetic data. Read
[sanitas-security-operations](../sanitas-security-operations/SKILL.md) before
touching anything that is already running.

**Only one stack can run per machine.** Container names and ports are fixed, and
other agents may be using them.

## Before starting

Check what is running and whose it is. If anything listed isn't yours, stop and
ask.

```bash
docker ps --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'
ss -tln | grep -E ':(543[2-4]|6379|800[1-69]|908[01]|9092|5173)\b' || true
```

This matters because `./start.sh` skips a service whose port is taken and goes
on. You could be testing another checkout's code without noticing.

## Start, fill, try

```bash
./start.sh                 # needs Docker and JDK 25; logs are in logs/
python3 scripts/generate-synthetic-data.py --seed 42 --yes --output /tmp/sanitas-manifest.json
cd web && npm ci --ignore-scripts && npm run dev   # http://127.0.0.1:5173
```

- Ready means that `/actuator/health` answers on 8009 and 8001 to 8006. Lists
  fill a few seconds later, because they come from events.
- Each service runs in its own Gradle process. If memory is short, set
  `GRADLE_OPTS="-Xmx384m"` for `./start.sh`.
- In the web app, choose the manifest and pick a person. For API calls, get a
  test token from `dev-auth-server`; `scripts/verify-phase0-e2e.py` shows how.
- `--verify` makes the generator check the lists too.

## Stop

Stop only what you started.

```bash
./stop.sh
git checkout -- pids       # some pid files are tracked, and stopping deletes them
```

- `./stop.sh` also ends other processes whose command contains
  `healthcare-staffing`. Don't run it while someone else's stack or build is
  running.
- Stop the web server and any idle Gradle daemons you started, by process ID.
- Data stays in Docker volumes, separate for each checkout folder. Leave the
  volumes alone. `docker compose down -v` and `scripts/cleanup-datastores.sh`
  destroy data and need the owner's approval.

## Try someone else's pull request

Don't check it out over your own work. Unpack it into a new, empty folder:

```bash
git fetch origin pull/<number>/head
mkdir <empty folder> && git archive FETCH_HEAD | tar -x -C <empty folder>
```
