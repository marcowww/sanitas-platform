# Sanitas: instructions for agents

Sanitas is a Java/Spring Boot healthcare staffing platform with separate write
services, Kafka events and Redis read projections, and a React web app in
`web/`. The booking orchestrator also calls services over HTTP. Read the
relevant skill below before acting.

## Rules

- Inspect the current code, Git state and, if available, `ROADMAP.md` before
  making changes. Roadmap items describe goals, not necessarily working
  behavior; open questions need owner decisions.
- Keep each change focused. Follow service ownership and do not use a
  potentially stale read projection as the authority for a write decision.
- Treat inputs, messages and failures as untrusted. Do not silently drop a
  failure, claim an operation succeeded when its outcome is unknown, or assume
  retries, replay or compensation are safe without proof.
- Use synthetic data for development and evidence. Do not expose personal
  data, secrets or production logs in code, tools, reports or public artifacts.
- Get human authorization before accessing non-local environments, deploying,
  merging, publishing or performing destructive actions. Verify the target and
  scope first. Never assume a shared local service is disposable.
- Validate the behavior changed and report exact results and limitations. Do
  not claim that a check, workflow or guard exists unless it actually does.
- Parallelize only independent work. Give each agent explicit ownership; avoid
  concurrent edits to the same files or shared contracts. Isolate worktrees and
  test resources, and integrate dependent changes in sequence.
- Ask the owner about unresolved product, safety or compatibility decisions.
  Leave unrelated user changes intact.

## Rules a check enforces

`python3 scripts/check-project-rules.py` takes about a second. Run it before every
push; pull requests run it too. When it fails, fix the cause. Don't change the
check or its lists only to get past it.

| Rule | Why |
|---|---|
| Every event type is mapped by name in each service that sends or receives it | An unknown type stops the consumer (#127) |
| Every listener's service declares the topic and starts at `earliest` | Events were skipped (#123) |
| Text and coordinates in events are on a reviewed list | Private details reached every consumer (#125, #127) |
| Every service and listener carries `X-Correlation-Id` | A request couldn't be followed (#127) |
| Every conflict `reasonCode` has everyday wording in the web app | People would see technical text |
| Every skill can be found by each tool, and its links work | Agents miss rules they can't find |

The checker reads the source text, so it can't show that behavior is right. The
other rules on this page still depend on you and the reviewer.

## Where to look

| For | Go to |
|---|---|
| Current state and decided rules | `README.md`, `ROADMAP.md`, `docs/adr/` |
| API contracts | `API_SUMMARY.md` |
| Next: carers taking shifts | GitHub issue #80 |
| Carer app, care home app and platform console | GitHub milestone 23, start at #133 |
| MCP and agents | GitHub milestone 24, start at #188 |
| Everything required before real users | GitHub milestone 22 |
| Assumptions waiting for the owner | GitHub issues #136 and #216 |

## Skills

The only copy of each skill is in `.github/skills/`. Every tool finds it there:

- **GitHub Copilot** reads `.github/skills/` directly. Don't move the files.
- **Claude Code** uses one link per skill in `.claude/skills/`.
- **Gemini in Antigravity** uses `.agents/skills.json`, which names the folder.

After adding a skill, add its row below and its link:
`ln -s ../../.github/skills/<name> .claude/skills/<name>`

| Working on | Read |
|---|---|
| Service boundaries, commands, domain rules or contracts | [.github/skills/sanitas-architecture/SKILL.md](.github/skills/sanitas-architecture/SKILL.md) |
| An issue, change, review, handoff or parallel work | [.github/skills/sanitas-contributing/SKILL.md](.github/skills/sanitas-contributing/SKILL.md) |
| Kafka events, projections, replay or message failures | [.github/skills/sanitas-events-projections/SKILL.md](.github/skills/sanitas-events-projections/SKILL.md) |
| Personal data, credentials, local infrastructure or production access | [.github/skills/sanitas-security-operations/SKILL.md](.github/skills/sanitas-security-operations/SKILL.md) |
| The web app in `web/` | [.github/skills/sanitas-web/SKILL.md](.github/skills/sanitas-web/SKILL.md) |
| Starting, filling or stopping the local services | [.github/skills/sanitas-local-stack/SKILL.md](.github/skills/sanitas-local-stack/SKILL.md) |
| Taking an issue all the way to a pull request ready for review | [.github/skills/sanitas-full-stop/SKILL.md](.github/skills/sanitas-full-stop/SKILL.md) |
| Reviewing a branch or pull request | [.github/skills/review-pr/SKILL.md](.github/skills/review-pr/SKILL.md) |
| Tests, reproductions or validation evidence | [.github/skills/sanitas-testing/SKILL.md](.github/skills/sanitas-testing/SKILL.md) |

These are working instructions, not proof that the described protections are
already implemented. Update the relevant skill when its facts or workflow
change.
