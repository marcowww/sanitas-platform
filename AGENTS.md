# Sanitas: instructions for agents

Sanitas is a Java/Spring Boot healthcare staffing platform with separate write
services, Kafka events and Redis read projections. The booking orchestrator
also calls services over HTTP. Read the relevant skill below before acting.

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

## Skills

Repository-specific skills live in `.github/skills/`, a supported Copilot
project location. Other agents can read the linked files directly; automatic
discovery depends on the tool. Keep one copy of each skill and update these
links if the layout changes.

| Working on | Read |
|---|---|
| Service boundaries, commands, domain rules or contracts | [.github/skills/sanitas-architecture/SKILL.md](.github/skills/sanitas-architecture/SKILL.md) |
| An issue, change, review, handoff or parallel work | [.github/skills/sanitas-contributing/SKILL.md](.github/skills/sanitas-contributing/SKILL.md) |
| Kafka events, projections, replay or message failures | [.github/skills/sanitas-events-projections/SKILL.md](.github/skills/sanitas-events-projections/SKILL.md) |
| Personal data, credentials, local infrastructure or production access | [.github/skills/sanitas-security-operations/SKILL.md](.github/skills/sanitas-security-operations/SKILL.md) |
| Tests, reproductions or validation evidence | [.github/skills/sanitas-testing/SKILL.md](.github/skills/sanitas-testing/SKILL.md) |

These are working instructions, not proof that the described protections are
already implemented. Update the relevant skill when its facts or workflow
change.
