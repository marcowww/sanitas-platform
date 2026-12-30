#!/usr/bin/env python3
"""
Checks that catch mistakes this project has already made. Reads files only: no build, services or
network. See "Rules a check enforces" in AGENTS.md.

  1. events:   every event type is mapped by name in each service that sends or receives it (#127).
  2. topics:   every service that listens to a topic declares it and starts at 'earliest' (#123).
  3. privacy:  text and coordinates in an event must be on the reviewed list below (#125, #127).
  4. tracing:  every service and listener carries the X-Correlation-Id (#127).
  5. wording:  every conflict reasonCode has everyday wording in the web app.
  6. skills:   every skill can be found by Copilot, Claude Code and Antigravity, and links work.

It reads source text with simple patterns, so it can't prove that the behavior is right. When it
can't read something, it fails and says so.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys

import yaml

EVENTS = "shared/src/main/java/com/healthcare/staffing/shared/events"
REASON_CODES = "shared/src/main/java/com/healthcare/staffing/shared/error/ConflictReasonCodes.java"
WORDING = "web/src/components/ui.tsx"

# Types that can't hold typed text or a location. Everything else needs a line in REVIEWED_FIELDS.
SAFE_TYPES = {"UUID", "Instant", "BigDecimal", "int", "long", "boolean", "Integer", "Long", "Boolean"}

# Event fields someone has looked at: consumers need them, and they hold no contact details, health
# details or exact home address. Add a field only after asking which consumer needs it.
REVIEWED_FIELDS = {
    "BookingEvent": {"eventId", "actorId"},
    "CarerEvent": {"eventId", "actorId"},
    "InvitationEvent": {"eventId", "actorId"},
    "BookingCreated": {
        "shift", "grade", "location", "latitude", "longitude", "specialRequirements", "requiredQualifications",
    },
    "BookingChanges": {
        "shift", "grade", "location", "latitude", "longitude", "specialRequirements", "requiredQualifications",
    },
    # Carer coordinates are rounded by carer-service before they are sent.
    "NewCarer": {
        "firstName", "lastName", "location", "latitude", "longitude", "grade", "qualifications", "status",
    },
    "CarerChanges": {
        "firstName", "lastName", "location", "latitude", "longitude", "grade", "qualifications", "status",
    },
    "InvitationCreated": {"softExclusionReasons"},
}

# Known problem, not approved: people type these, and no consumer reads them. This list may only
# get shorter.
KNOWN_FREE_TEXT = {
    "BookingCancelled": {"cancellationReason"},
    "BookingModified": {"modificationReason"},
    "BookingPullout": {"pulloutReason"},
    "CarerUpdated": {"updateReason"},
}


def java(path: pathlib.Path) -> str:
    """Java source without comments."""
    return re.sub(r"/\*.*?\*/|^[ \t]*//[^\n]*", "", path.read_text(encoding="utf-8"), flags=re.S | re.M)


def service_sources(root: pathlib.Path) -> dict[str, dict[pathlib.Path, str]]:
    """Main Java sources of every module that is a Spring Boot application."""
    services = {}
    for main in sorted(root.glob("*/src/main/java")):
        sources = {path: java(path) for path in sorted(main.rglob("*.java"))}
        if any("@SpringBootApplication" in text for text in sources.values()):
            services[main.relative_to(root).parts[0]] = sources
    return services


def event_types(root: pathlib.Path) -> dict[str, dict[str, str]]:
    """Topic -> event name -> full class name. Events for 'x-events' live in events/x."""
    topics: dict[str, dict[str, str]] = {}
    for path in sorted((root / EVENTS).glob("*/*.java")):
        text = java(path)
        if re.search(rf"\b(?:class|record)\s+{path.stem}\b[^{{]*\b(?:extends|implements)\s+\w+Event\b", text) and not (
            re.search(rf"\babstract\s+class\s+{path.stem}\b", text)
        ):
            package = re.search(r"^\s*package\s+([\w.]+);", text, re.M)
            topics.setdefault(f"{path.parent.name}-events", {})[path.stem] = f"{package[1]}.{path.stem}"
    return topics


def kafka_settings(root: pathlib.Path, service: str, side: str) -> dict:
    path = root / service / "src/main/resources/application.yml"
    if not path.exists():
        return {}
    settings: object = next(iter(yaml.safe_load_all(path.read_text(encoding="utf-8"))), None)
    for key in ("spring", "kafka", side):
        settings = settings.get(key) if isinstance(settings, dict) else None
    return settings if isinstance(settings, dict) else {}


def type_mapping(settings: dict) -> dict[str, str]:
    raw = (settings.get("properties") or {}).get("spring.json.type.mapping") or ""
    pairs = (item.split(":", 1) for item in raw.split(",") if ":" in item)
    return {name.strip(): target.strip() for name, target in pairs}


def listened_topics(text: str) -> list[str] | None:
    """Topics of every @KafkaListener in a file, or None when one isn't written as plain text."""
    topics: list[str] = []
    for listener in re.finditer(r"@KafkaListener\b", text):
        value = re.match(r"\s*\([^@]*?\btopics\s*=\s*(\{[^}]*\}|\"[^\"]*\")", text[listener.end():])
        names = re.findall(r'"([^"]+)"', value[1]) if value else []
        if not names or any("$" in name or "#" in name for name in names):
            return None
        topics += names
    return topics


def check_events_and_topics(root: pathlib.Path) -> list[str]:
    errors = []
    topics = event_types(root)
    if not topics:
        return [f"no event types found in {EVENTS}: has the folder moved?"]
    names = {name: target for types in topics.values() for name, target in types.items()}

    def missing(mapping: dict[str, str], wanted: dict[str, str], where: str) -> list[str]:
        return [
            f"{where}: spring.json.type.mapping needs {name}:{target}"
            for name, target in wanted.items() if mapping.get(name) != target
        ]

    for service, sources in service_sources(root).items():
        code = "\n".join(sources.values())
        sent = {name: target for name, target in names.items() if re.search(rf"\bnew\s+{name}\s*\(", code)}
        if sent:
            errors += missing(type_mapping(kafka_settings(root, service, "producer")), sent, f"{service} producer")

        consumer = kafka_settings(root, service, "consumer")
        listened = set()
        for path, text in sources.items():
            found = listened_topics(text)
            if found is None:
                errors.append(f"{path.relative_to(root)}: write the @KafkaListener topic as plain text so it can be checked")
            listened.update(found or [])
            if found != [] and "CorrelationIds." not in text:
                errors.append(f"{path.relative_to(root)}: the listener ignores the X-Correlation-Id header (use CorrelationIds)")
        for topic in sorted(listened):
            if topic not in topics:
                errors.append(f"{service}: listens to '{topic}', but {EVENTS} has no event types for it")
                continue
            if not re.search(rf'TopicBuilder\s*\.name\(\s*"{re.escape(topic)}"\s*\)', code):
                errors.append(f"{service}: declare a NewTopic for '{topic}', so it exists before the listener starts")
        # A half-filled mapping is a trap for the listener that comes next, so it counts too (#127).
        mapping = type_mapping(consumer)
        for topic, types in topics.items():
            if topic in listened or mapping.keys() & types.keys():
                errors += missing(mapping, types, f"{service} consumer of {topic}")
        if (listened or consumer.get("group-id")) and consumer.get("auto-offset-reset") != "earliest":
            errors.append(f"{service}: set auto-offset-reset to 'earliest', or events can be skipped")
    return errors


def event_fields(path: pathlib.Path) -> list[tuple[str, str]]:
    """(type, name) of the fields of a class, or the components of a record."""
    text = re.sub(r"@\w+(?:\([^)]*\))?", "", java(path))
    fields = [
        (kind, name) for modifiers, kind, name in re.findall(
            r"^[ \t]*((?:(?:private|protected|public|static|final|transient)\s+)+)([\w.]+(?:<[^;=()]*>)?(?:\[\])?)\s+(\w+)\s*(?:=[^;]*)?;",
            text, re.M)
        if "static" not in modifiers
    ]
    record = re.search(rf"\brecord\s+{path.stem}\s*\(([^)]*)\)", text)
    if record:
        parts = re.split(r",(?![^<]*>)", record[1])
        fields += [tuple(part.rsplit(None, 1)) for part in map(str.strip, parts) if part]
    return fields


def check_event_privacy(root: pathlib.Path) -> list[str]:
    errors = []
    paths = sorted((root / EVENTS).glob("*/*.java"))
    enums = {path.stem for path in paths if re.search(rf"\benum\s+{path.stem}\b", java(path))}
    parts = {path.stem for path in paths} - enums  # checked themselves
    seen: dict[str, set[str]] = {}
    for path in paths:
        if path.stem in enums:
            continue
        allowed = REVIEWED_FIELDS.get(path.stem, set()) | KNOWN_FREE_TEXT.get(path.stem, set())
        for kind, name in event_fields(path):
            if kind in SAFE_TYPES | enums | parts:
                continue
            if kind in {"LocalDateTime", "LocalDate", "LocalTime"}:
                errors.append(f"{path.relative_to(root)}: '{name}' has no time zone, use Instant")
                continue
            seen.setdefault(path.stem, set()).add(name)
            if name not in allowed:
                errors.append(
                    f"{path.relative_to(root)}: '{name}' ({kind}) can carry personal details to every consumer. "
                    "Use a code, leave it out, or have it reviewed and add it to REVIEWED_FIELDS"
                )
    for listing in (REVIEWED_FIELDS, KNOWN_FREE_TEXT):
        for event, fields in listing.items():
            for name in sorted(fields - seen.get(event, set())):
                errors.append(f"scripts/check-project-rules.py: {event}.{name} no longer exists, remove it from the list")
    return errors


def check_tracing(root: pathlib.Path) -> list[str]:
    services = service_sources(root)
    if not services:
        return ["no Spring Boot services found: has the layout changed?"]
    return [
        f"{service}: register CorrelationIdServletFilter, or requests can't be followed across services"
        for service, sources in services.items()
        if not any("new CorrelationIdServletFilter(" in text for text in sources.values())
    ]


def check_wording(root: pathlib.Path) -> list[str]:
    codes = re.findall(r'static\s+final\s+String\s+\w+\s*=\s*"(\w+)"', java(root / REASON_CODES))
    table = re.search(r"^const REASONS\b[^{]*\{(.*?)^\}", (root / WORDING).read_text(encoding="utf-8"), re.S | re.M)
    if not codes or not table:
        return [f"can't read the codes in {REASON_CODES} or the REASONS table in {WORDING}"]
    worded = set(re.findall(r"^\s*(\w+):", table[1], re.M))
    return [f"{WORDING}: add everyday wording for {code} to REASONS" for code in codes if code not in worded]


def check_skills(root: pathlib.Path) -> list[str]:
    errors = []
    router = (root / "AGENTS.md").read_text(encoding="utf-8")
    skills = {path.name for path in (root / ".github/skills").iterdir() if path.is_dir()}
    links = root / ".claude/skills"
    linked = {path.name for path in links.iterdir()} if links.is_dir() else set()

    for name in sorted(skills):
        path = root / ".github/skills" / name / "SKILL.md"
        header = re.match(r"---\n(.*?)\n---\n", path.read_text(encoding="utf-8"), re.S) if path.exists() else None
        fields = yaml.safe_load(header[1]) if header else None
        if not isinstance(fields, dict) or fields.get("name") != name or not fields.get("description"):
            errors.append(f".github/skills/{name}/SKILL.md: needs a header with 'name: {name}' and a description")
        if name not in linked or (links / name).resolve() != path.parent.resolve():
            errors.append(f"Claude Code can't find {name}: ln -s ../../.github/skills/{name} .claude/skills/{name}")
        if f"(.github/skills/{name}/SKILL.md)" not in router:
            errors.append(f"AGENTS.md: add a row for {name}")
    errors += [f".claude/skills/{name}: no such skill in .github/skills" for name in sorted(linked - skills)]

    manifest = root / ".agents/skills.json"
    entries = json.loads(manifest.read_text(encoding="utf-8")).get("entries", []) if manifest.exists() else []
    if {"path": ".github/skills"} not in entries:
        errors.append(".agents/skills.json: Antigravity needs an entry with the path .github/skills")

    for path in [root / "AGENTS.md", *sorted((root / ".github/skills").glob("*/*.md"))]:
        for target in re.findall(r"\]\(([^)#\s]+)", path.read_text(encoding="utf-8")):
            if "://" not in target and not (path.parent / target).exists():
                errors.append(f"{path.relative_to(root)}: broken link {target}")
    return errors


CHECKS = [check_events_and_topics, check_event_privacy, check_tracing, check_wording, check_skills]


def run_checks(root: pathlib.Path) -> list[str]:
    errors = []
    for check in CHECKS:
        try:
            errors += check(root)
        except (OSError, ValueError, yaml.YAMLError) as error:
            errors.append(f"{check.__name__} could not finish: {error}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description="Check the project rules that a script can check.")
    parser.add_argument("--root", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parent.parent)
    root = parser.parse_args().root.resolve()
    errors = run_checks(root)
    for error in errors:
        print(f"ERROR: {error}", file=sys.stderr)
    if errors:
        print(f"\n{len(errors)} problem(s). The rules are explained in AGENTS.md.", file=sys.stderr)
        return 1
    print("Project rules: all checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
