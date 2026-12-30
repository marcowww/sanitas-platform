#!/usr/bin/env python3
"""Each test breaks one rule in a copy of the repository and expects scripts/check-project-rules.py to notice."""

from __future__ import annotations

import importlib.util
import pathlib
import shutil
import tempfile
import unittest

SCRIPT_PATH = pathlib.Path(__file__).resolve().parent / "check-project-rules.py"
SPEC = importlib.util.spec_from_file_location("check_project_rules", SCRIPT_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)

REPO = SCRIPT_PATH.parent.parent
IGNORED = shutil.ignore_patterns(
    ".git", ".gradle", "build", "node_modules", "dist", "logs", "pids", "test", ".agent-handoff", "worktrees",
)
INVITATION = "invitation-service/src/main"
LISTENER = f"{INVITATION}/java/com/healthcare/staffing/invitation/eventhandler/BookingEventConsumer.java"
VIEWS = "view-maintenance-service/src/main"


class CheckProjectRulesTest(unittest.TestCase):
    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name) / "repo"
        shutil.copytree(REPO, self.root, symlinks=True, ignore=IGNORED)

    def edit(self, path: str, old: str, new: str) -> None:
        file = self.root / path
        text = file.read_text(encoding="utf-8")
        self.assertIn(old, text, f"the test no longer matches {path}")
        file.write_text(text.replace(old, new), encoding="utf-8")

    def assert_only_problem(self, *parts: str, count: int = 1) -> None:
        errors = MOD.run_checks(self.root)
        self.assertEqual(count, len(errors), errors)
        for part in parts:
            self.assertTrue(any(part in error for error in errors), (part, errors))

    def test_the_repository_passes(self) -> None:
        self.assertEqual([], MOD.run_checks(REPO))
        self.assertEqual([], MOD.run_checks(self.root))

    def test_a_new_event_must_be_mapped_by_every_consumer(self) -> None:
        (self.root / MOD.EVENTS / "booking/BookingReopened.java").write_text(
            "package com.healthcare.staffing.shared.events.booking;\n"
            "public class BookingReopened extends BookingEvent {\n}\n", encoding="utf-8")
        self.assert_only_problem(
            "invitation-service consumer of booking-events", "view-maintenance-service consumer of booking-events",
            "BookingReopened:com.healthcare.staffing.shared.events.booking.BookingReopened", count=2)

    def test_a_sender_must_map_what_it_sends(self) -> None:
        self.edit("carer-service/src/main/resources/application.yml",
                  "CarerDeleted:com.healthcare.staffing.shared.events.carer.CarerDeleted", "")
        self.assert_only_problem("carer-service producer", "CarerDeleted")

    def test_a_mapping_to_the_wrong_class_is_found(self) -> None:
        self.edit(f"{VIEWS}/resources/application.yml", "NewCarer:com.healthcare.staffing.shared.events.carer.NewCarer",
                  "NewCarer:com.healthcare.staffing.shared.events.carer.CarerUpdated")
        self.assert_only_problem("view-maintenance-service consumer of carer-events", "NewCarer")

    def test_a_listener_must_start_at_the_earliest_event(self) -> None:
        self.edit(f"{INVITATION}/resources/application.yml", "auto-offset-reset: earliest", "auto-offset-reset: latest")
        self.assert_only_problem("invitation-service", "auto-offset-reset")

    def test_a_listener_must_declare_its_topic(self) -> None:
        self.edit(f"{VIEWS}/java/com/healthcare/staffing/viewmaintenance/config/ViewMaintenanceKafkaConfig.java",
                  '"carer-events"', '"other-events"')
        self.assert_only_problem("declare a NewTopic for 'carer-events'")

    def test_an_unreadable_or_unknown_topic_fails(self) -> None:
        self.edit(LISTENER, 'topics = "booking-events"', "topics = TOPIC")
        self.assert_only_problem("write the @KafkaListener topic as plain text")
        self.edit(LISTENER, "topics = TOPIC", 'topics = "payment-events"')
        self.assert_only_problem("listens to 'payment-events'")

    def test_a_listener_must_keep_the_correlation_id(self) -> None:
        self.edit(LISTENER, "CorrelationIds.", "Ids.")
        self.assert_only_problem("BookingEventConsumer.java", "X-Correlation-Id")

    def test_a_service_must_register_the_correlation_filter(self) -> None:
        self.edit("read-api-service/src/main/java/com/healthcare/staffing/readapi/ReadApiServiceApplication.java",
                  "return new CorrelationIdServletFilter();", "return null;")
        self.assert_only_problem("read-api-service: register CorrelationIdServletFilter")

    def test_new_text_and_coordinates_in_events_need_a_review(self) -> None:
        event = f"{MOD.EVENTS}/invitation/InvitationDeclined.java"
        self.edit(event, "private Instant respondedAt;",
                  "private Instant respondedAt;\n    private String reason;\n    private Double latitude;\n"
                  "    private java.util.Map<String, Object> extra = null;\n    // private String unused;")
        self.assert_only_problem("'reason' (String)", "'latitude' (Double)", "'extra'", count=3)

    def test_records_are_read_too(self) -> None:
        (self.root / MOD.EVENTS / "invitation/InvitationNote.java").write_text(
            "package com.healthcare.staffing.shared.events.invitation;\n"
            "public record InvitationNote(@NotNull UUID id, java.util.Map<String, String> notes) {\n}\n", encoding="utf-8")
        self.assert_only_problem("'notes'")

    def test_a_time_without_a_zone_is_found(self) -> None:
        self.edit(f"{MOD.EVENTS}/invitation/InvitationExpired.java", "private Instant expiredAt;",
                  "private LocalDateTime expiredAt;")
        self.assert_only_problem("'expiredAt' has no time zone")

    def test_the_known_problem_list_must_shrink_with_the_code(self) -> None:
        self.edit(f"{MOD.EVENTS}/booking/BookingPullout.java", "private String pulloutReason;", "")
        self.assert_only_problem("BookingPullout.pulloutReason no longer exists")

    def test_a_reason_code_needs_wording(self) -> None:
        self.edit(MOD.REASON_CODES, "private ConflictReasonCodes()",
                  'public static final String SHIFT_ON_HOLD = "SHIFT_ON_HOLD";\n    private ConflictReasonCodes()')
        self.assert_only_problem("wording for SHIFT_ON_HOLD")

    def test_a_skill_must_be_findable_by_every_tool(self) -> None:
        (self.root / ".claude/skills/sanitas-web").unlink()
        self.assert_only_problem("Claude Code can't find sanitas-web")
        (self.root / ".agents/skills.json").write_text('{"entries": []}', encoding="utf-8")
        self.edit("AGENTS.md", "(.github/skills/sanitas-testing/SKILL.md)", "(README.md)")
        self.assert_only_problem("Antigravity", "add a row for sanitas-testing", count=3)

    def test_skill_headers_and_links_must_be_right(self) -> None:
        self.edit(".github/skills/sanitas-web/SKILL.md", "name: sanitas-web", "name: web")
        self.edit(".github/skills/sanitas-web/SKILL.md", "](../../../web/README.md)", "](../../../web/MISSING.md)")
        self.assert_only_problem("needs a header with 'name: sanitas-web'", "broken link", count=2)

    def test_a_moved_file_fails_clearly(self) -> None:
        (self.root / MOD.WORDING).unlink()
        self.assert_only_problem("check_wording could not finish")


if __name__ == "__main__":
    unittest.main()
