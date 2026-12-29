package com.healthcare.staffing.shared.eligibility;

import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateCarer;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateShift;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CarerScheduleSummary;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.EligibilityEvaluation;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ExclusionReason;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ScheduledInterval;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HardEligibilityEvaluatorTest {

    private final HardEligibilityEvaluator evaluator = new HardEligibilityEvaluator();

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID FACILITY_ID = UUID.randomUUID();
    private static final Instant START = Instant.parse("2027-05-01T08:00:00Z");
    private static final Instant END = Instant.parse("2027-05-01T16:00:00Z");

    @Test
    void passesWhenAllHardAndSoftRulesAreSatisfied() {
        CandidateCarer carer = new CandidateCarer(
                UUID.randomUUID(), ORG_ID, "RN", List.of("BLS", "ACLS"),
                "London", 51.5074, -0.1278, WorkAuthorization.UNRESTRICTED, 20, "ACTIVE");
        CandidateShift shift = new CandidateShift(
                UUID.randomUUID(), ORG_ID, FACILITY_ID, "RN", List.of("BLS"),
                "London", 51.5150, -0.1410, START, END, "OPEN");

        EligibilityEvaluation result = evaluator.evaluate(carer, CarerScheduleSummary.empty(), shift);

        assertTrue(result.canAssign());
        assertTrue(result.isTargetedInviteCandidate());
        assertTrue(result.isDefaultFeedMatch());
        assertNotNull(result.distanceMiles());
        assertTrue(result.distanceMiles() < 2.0);
        assertTrue(result.hardEligibilityReasons().isEmpty());
        assertTrue(result.hardAvailabilityReasons().isEmpty());
        assertTrue(result.softExclusionReasons().isEmpty());
    }

    @Test
    void allowsTargetedInviteWhenOnlySoftPreferenceIsExceeded() {
        // Central London to Reading (~36 miles): inside 50-mile hard catchment, exceeds 15-mile carer preference
        CandidateCarer carer = new CandidateCarer(
                UUID.randomUUID(), ORG_ID, "RN", List.of("BLS"),
                "London", 51.5074, -0.1278, WorkAuthorization.RESTRICTED, 15, "ACTIVE");
        CandidateShift shift = new CandidateShift(
                UUID.randomUUID(), ORG_ID, FACILITY_ID, "RN", List.of("BLS"),
                "Reading", 51.4543, -0.9781, START, END, "OPEN");

        EligibilityEvaluation result = evaluator.evaluate(carer, CarerScheduleSummary.empty(), shift);

        assertTrue(result.hardEligible());
        assertTrue(result.hardAvailable());
        assertFalse(result.softEligible());
        assertTrue(result.canAssign());
        assertTrue(result.isTargetedInviteCandidate());
        assertFalse(result.isDefaultFeedMatch());
        assertEquals(List.of(ExclusionReason.EXCEEDS_CARER_TRAVEL_RADIUS), result.softExclusionReasons());
    }

    @Test
    void hardExcludesOutsidePlatformCatchmentAndCollectsMultipleHardViolations() {
        // London to Manchester (~163 miles): outside 50-mile hard catchment + wrong org + wrong grade + missing qual + NONE visa + BOOKED shift
        CandidateCarer carer = new CandidateCarer(
                UUID.randomUUID(), UUID.randomUUID(), "HCA", List.of("BLS"),
                "London", 51.5074, -0.1278, WorkAuthorization.NONE, 50, "SUSPENDED");
        CandidateShift shift = new CandidateShift(
                UUID.randomUUID(), ORG_ID, FACILITY_ID, "RN", List.of("BLS", "ACLS"),
                "Manchester", 53.4808, -2.2426, START, END, "BOOKED");

        EligibilityEvaluation result = evaluator.evaluate(carer, CarerScheduleSummary.empty(), shift);

        assertFalse(result.canAssign());
        assertFalse(result.isTargetedInviteCandidate());
        assertTrue(result.hardEligibilityReasons().containsAll(List.of(
                ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION,
                ExclusionReason.SHIFT_NOT_OPEN,
                ExclusionReason.CARER_NOT_ACTIVE,
                ExclusionReason.GRADE_MISMATCH,
                ExclusionReason.MISSING_REQUIRED_QUALIFICATIONS,
                ExclusionReason.INSUFFICIENT_WORK_AUTHORIZATION,
                ExclusionReason.OUTSIDE_PLATFORM_CATCHMENT)));
    }

    @Test
    void enforcesHalfOpenBookedOverlapAndAllowsBackToBackShifts() {
        CandidateCarer carer = new CandidateCarer(
                UUID.randomUUID(), ORG_ID, "RN", List.of("BLS"),
                "London", null, null, WorkAuthorization.UNRESTRICTED, 50, "ACTIVE");
        CandidateShift shift = new CandidateShift(
                UUID.randomUUID(), ORG_ID, FACILITY_ID, "RN", List.of("BLS"),
                "London", null, null, START, END, "OPEN");

        CarerScheduleSummary backToBack = new CarerScheduleSummary(List.of(
                new ScheduledInterval(UUID.randomUUID(), Instant.parse("2027-05-01T00:00:00Z"), START),
                new ScheduledInterval(UUID.randomUUID(), END, Instant.parse("2027-05-01T22:00:00Z"))));
        assertTrue(evaluator.evaluate(carer, backToBack, shift).canAssign());

        CarerScheduleSummary overlapping = new CarerScheduleSummary(List.of(
                new ScheduledInterval(UUID.randomUUID(), Instant.parse("2027-05-01T15:00:00Z"), Instant.parse("2027-05-01T22:00:00Z"))));
        EligibilityEvaluation overlapResult = evaluator.evaluate(carer, overlapping, shift);
        assertFalse(overlapResult.canAssign());
        assertFalse(overlapResult.hardAvailable());
        assertEquals(List.of(ExclusionReason.BOOKED_SHIFT_OVERLAP), overlapResult.hardAvailabilityReasons());
    }

    @Test
    void rejectsNilLegacyTenantAndNonPositiveCatchmentRadius() {
        assertThrows(IllegalArgumentException.class, () -> new HardEligibilityEvaluator(0));
        assertThrows(IllegalArgumentException.class, () -> new HardEligibilityEvaluator(-10));

        CandidateCarer legacyCarer = new CandidateCarer(
                UUID.randomUUID(), HardEligibilityEvaluator.LEGACY_UNSCOPED_TENANT_ID, "RN", List.of("BLS"),
                "London", null, null, WorkAuthorization.UNRESTRICTED, 50, "ACTIVE");
        CandidateShift legacyShift = new CandidateShift(
                UUID.randomUUID(), HardEligibilityEvaluator.LEGACY_UNSCOPED_TENANT_ID, FACILITY_ID, "RN", List.of("BLS"),
                "London", null, null, START, END, "OPEN");

        EligibilityEvaluation result = evaluator.evaluate(legacyCarer, CarerScheduleSummary.empty(), legacyShift);
        assertFalse(result.canAssign());
        assertTrue(result.hardEligibilityReasons().contains(ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION));
    }

    @Test
    void unknownDistanceWithoutCoordinatesRemainsSoftExclusionUntilPhase3Geocoding() {
        // Owner decision (#6): coordinates are optional until Phase 3 PF-01 facility geocoding,
        // so differing location labels without coordinates produce DISTANCE_UNAVAILABLE as a soft
        // exclusion (excluded from default feed, surfaced on targeted invites, allowed on write-side).
        CandidateCarer carer = new CandidateCarer(
                UUID.randomUUID(), ORG_ID, "RN", List.of("BLS"),
                "East London", null, null, WorkAuthorization.UNRESTRICTED, 25, "ACTIVE");
        CandidateShift shift = new CandidateShift(
                UUID.randomUUID(), ORG_ID, FACILITY_ID, "RN", List.of("BLS"),
                "London", null, null, START, END, "OPEN");

        EligibilityEvaluation result = evaluator.evaluate(carer, CarerScheduleSummary.empty(), shift);

        assertNull(result.distanceMiles());
        assertTrue(result.hardEligible());
        assertTrue(result.hardAvailable());
        assertFalse(result.softEligible());
        assertTrue(result.canAssign());
        assertTrue(result.isTargetedInviteCandidate());
        assertFalse(result.isDefaultFeedMatch());
        assertEquals(List.of(ExclusionReason.DISTANCE_UNAVAILABLE), result.softExclusionReasons());
    }
}
