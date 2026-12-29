package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class EligibilityRulesEngineTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final double LONDON_LAT = 51.5074;
    private static final double LONDON_LON = -0.1278;
    private static final double WATFORD_LAT = 51.6565;   // ~15.3 miles from London
    private static final double WATFORD_LON = -0.3903;
    private static final double OXFORD_LAT = 51.7520;    // ~51.3 miles from London (>50 mile platform catchment)
    private static final double OXFORD_LON = -1.2577;

    private EligibilityRulesEngine eligibilityRulesEngine;

    @BeforeEach
    void setUp() {
        eligibilityRulesEngine = new EligibilityRulesEngine();
    }

    @Test
    void evaluate_SameGradeQualificationsAndLocation_PassesAllTiers() {
        var carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS", "ACLS"), "London", WorkAuthorization.UNRESTRICTED, 50);
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));

        var result = eligibilityRulesEngine.evaluate(carer, EligibilityRulesEngine.CarerScheduleSummary.empty(), booking);
        assertTrue(result.hardEligible());
        assertTrue(result.hardAvailable());
        assertTrue(result.softEligible());
        assertTrue(result.softAvailable());
        assertTrue(result.canAssign());
        assertTrue(result.isDefaultFeedMatch());
        assertEquals(0.0, result.distanceMiles());
        assertTrue(result.hardEligibilityReasons().isEmpty());
        assertTrue(result.hardAvailabilityReasons().isEmpty());
        assertTrue(result.softExclusionReasons().isEmpty());
    }

    @Test
    void evaluate_PlatformCatchmentIsHardAndCarerRadiusIsSoftNarrowingOnly() {
        // Unset carer maxTravelDistance inherits the 50-mile platform catchment
        var carerNoPref = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "London", LONDON_LAT, LONDON_LON,
                WorkAuthorization.UNRESTRICTED, null, "ACTIVE");
        var watfordShift = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS"), "Watford", WATFORD_LAT, WATFORD_LON, null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        var oxfordShift = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS"), "Oxford", OXFORD_LAT, OXFORD_LON, null,
                Instant.parse("2027-05-02T08:00:00Z"), Instant.parse("2027-05-02T16:00:00Z"));

        // Within 50-mile platform catchment, carer with no preference -> full match
        var withinCatchment = eligibilityRulesEngine.evaluate(
                carerNoPref, EligibilityRulesEngine.CarerScheduleSummary.empty(), watfordShift);
        assertTrue(withinCatchment.isDefaultFeedMatch());
        assertNotNull(withinCatchment.distanceMiles());
        assertTrue(withinCatchment.distanceMiles() > 14.0 && withinCatchment.distanceMiles() < 17.0);

        // Beyond 50-mile platform catchment (Oxford ~51.3 mi) -> hard-excluded even with no preference
        var outsideCatchment = eligibilityRulesEngine.evaluate(
                carerNoPref, EligibilityRulesEngine.CarerScheduleSummary.empty(), oxfordShift);
        assertFalse(outsideCatchment.hardEligible());
        assertFalse(outsideCatchment.canAssign());
        assertFalse(outsideCatchment.isTargetedInviteCandidate());
        assertFalse(outsideCatchment.isDefaultFeedMatch());
        assertTrue(outsideCatchment.hardEligibilityReasons().contains(
                EligibilityRulesEngine.ExclusionReason.OUTSIDE_PLATFORM_CATCHMENT));

        // Carer narrows personal preference to 10 miles -> Watford (~15.3 mi) is soft-excluded from default feed
        // but remains hard-eligible for targeted hospital invite (D-17 / PF-53)
        carerNoPref.setMaxTravelDistance(10);
        var narrowedSoftExclusion = eligibilityRulesEngine.evaluate(
                carerNoPref, EligibilityRulesEngine.CarerScheduleSummary.empty(), watfordShift);
        assertTrue(narrowedSoftExclusion.hardEligible());
        assertTrue(narrowedSoftExclusion.hardAvailable());
        assertTrue(narrowedSoftExclusion.isTargetedInviteCandidate());
        assertFalse(narrowedSoftExclusion.softEligible());
        assertFalse(narrowedSoftExclusion.isDefaultFeedMatch());
        assertEquals(
                List.of(EligibilityRulesEngine.ExclusionReason.EXCEEDS_CARER_TRAVEL_RADIUS),
                narrowedSoftExclusion.softExclusionReasons());
    }

    @Test
    void evaluate_NullOrMismatchedLocationsWithoutCoordinatesNeverNpeAndFlagDistanceUnavailable() {
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS"), "Manchester", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));

        // Null location does not NPE
        var nullLocationCarer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), null, WorkAuthorization.UNRESTRICTED, 25);
        var nullLocResult = eligibilityRulesEngine.evaluate(
                nullLocationCarer, EligibilityRulesEngine.CarerScheduleSummary.empty(), booking);
        assertNull(nullLocResult.distanceMiles());
        assertTrue(nullLocResult.hardEligible());
        assertFalse(nullLocResult.softEligible());
        assertEquals(
                List.of(EligibilityRulesEngine.ExclusionReason.DISTANCE_UNAVAILABLE),
                nullLocResult.softExclusionReasons());

        // Different city without coordinates does NOT invent a hashCode() distance
        var londonCarer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);
        var diffLocResult = eligibilityRulesEngine.evaluate(
                londonCarer, EligibilityRulesEngine.CarerScheduleSummary.empty(), booking);
        assertNull(diffLocResult.distanceMiles());
        assertFalse(diffLocResult.isDefaultFeedMatch());
        assertEquals(
                List.of(EligibilityRulesEngine.ExclusionReason.DISTANCE_UNAVAILABLE),
                diffLocResult.softExclusionReasons());

        // Matching city label (case-insensitive trimmed) yields 0.0 miles without coordinates
        var matchingLabelCarer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "  manchester ", WorkAuthorization.UNRESTRICTED, 50);
        var sameLocResult = eligibilityRulesEngine.evaluate(
                matchingLabelCarer, EligibilityRulesEngine.CarerScheduleSummary.empty(), booking);
        assertEquals(0.0, sameLocResult.distanceMiles());
        assertTrue(sameLocResult.isDefaultFeedMatch());
    }

    @Test
    void evaluate_ScheduleOverlapFailsHardAvailabilityWhileBackToBackPasses() {
        var carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);
        var bookedInterval = new EligibilityRulesEngine.ScheduledInterval(
                UUID.randomUUID(),
                Instant.parse("2027-05-01T08:00:00Z"),
                Instant.parse("2027-05-01T16:00:00Z"));
        var schedule = new EligibilityRulesEngine.CarerScheduleSummary(List.of(bookedInterval));

        var overlappingShift = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "LATE", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T14:00:00Z"), Instant.parse("2027-05-01T22:00:00Z"));
        var overlapResult = eligibilityRulesEngine.evaluate(carer, schedule, overlappingShift);
        assertTrue(overlapResult.hardEligible());
        assertFalse(overlapResult.hardAvailable());
        assertFalse(overlapResult.canAssign());
        assertFalse(overlapResult.isTargetedInviteCandidate());
        assertEquals(
                List.of(EligibilityRulesEngine.ExclusionReason.BOOKED_SHIFT_OVERLAP),
                overlapResult.hardAvailabilityReasons());

        var backToBackShift = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "LATE", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T16:00:00Z"), Instant.parse("2027-05-01T22:00:00Z"));
        var backToBackResult = eligibilityRulesEngine.evaluate(carer, schedule, backToBackShift);
        assertTrue(backToBackResult.isDefaultFeedMatch());
        assertTrue(backToBackResult.hardAvailabilityReasons().isEmpty());
    }

    @Test
    void evaluate_RestrictedWorkAuthorizationDoesNotUseFacilityHashMock() {
        var carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "London", WorkAuthorization.RESTRICTED, 50);

        for (int i = 0; i < 30; i++) {
            var booking = new EligibilityRulesEngine.BookingProjection(
                    UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                    List.of("BLS"), "London", null,
                    Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
            assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking),
                    "RESTRICTED work authorization must not be randomly rejected by facilityId.hashCode()");
        }
    }

    @Test
    void evaluate_CollectsAllHardComplianceReasonsWithoutShortCircuiting() {
        var carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_B, "Test", "Carer", "HCA",
                List.of("BLS"), "London", WorkAuthorization.NONE, 50, "SUSPENDED");
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS", "ACLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        booking.setStatus("BOOKED");

        var result = eligibilityRulesEngine.evaluate(carer, EligibilityRulesEngine.CarerScheduleSummary.empty(), booking);
        assertFalse(result.hardEligible());
        assertTrue(result.hardEligibilityReasons().containsAll(List.of(
                EligibilityRulesEngine.ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION,
                EligibilityRulesEngine.ExclusionReason.SHIFT_NOT_OPEN,
                EligibilityRulesEngine.ExclusionReason.CARER_NOT_ACTIVE,
                EligibilityRulesEngine.ExclusionReason.GRADE_MISMATCH,
                EligibilityRulesEngine.ExclusionReason.MISSING_REQUIRED_QUALIFICATIONS,
                EligibilityRulesEngine.ExclusionReason.INSUFFICIENT_WORK_AUTHORIZATION
        )));
    }

    @Test
    void isCarerEligibleForBooking_NoRequiredQualifications_ShouldAcceptCarerWithoutQualifications() {
        var carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "RN",
                null, "London", WorkAuthorization.UNRESTRICTED, 50);
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of(), "London", null, Instant.parse("2027-01-01T08:00:00Z"),
                Instant.parse("2027-01-01T16:00:00Z"));

        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));
    }

    @Test
    void carerProjectionJsonExcludesPiiAndFailsClosedOnMissingWorkAuthorizationOrExplicitNullStatus() {
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "DAY", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null, Instant.parse("2027-01-01T08:00:00Z"),
                Instant.parse("2027-01-01T16:00:00Z"));
        JsonMapper mapper = JsonMapper.builder().build();
        UUID carerId = UUID.randomUUID();

        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Test", "Carer", "RN",
                List.of("BLS"), "London", LONDON_LAT, LONDON_LON,
                WorkAuthorization.UNRESTRICTED, 50, "ACTIVE");
        String serialized = mapper.writeValueAsString(projection);
        assertFalse(serialized.contains("email"));
        assertFalse(serialized.contains("phone"));
        assertFalse(serialized.contains("visaStatus"));

        String explicitNullStatusJson = """
                {
                  "carerId": "%s",
                  "organisationId": "%s",
                  "firstName": "Test",
                  "lastName": "Carer",
                  "grade": "RN",
                  "qualifications": ["BLS"],
                  "location": "London",
                  "workAuthorization": "UNRESTRICTED",
                  "maxTravelDistance": 50,
                  "status": null
                }
                """.formatted(carerId, ORG_A);
        EligibilityRulesEngine.CarerProjection nullStatusCarer =
                mapper.readValue(explicitNullStatusJson, EligibilityRulesEngine.CarerProjection.class);
        assertNull(nullStatusCarer.getStatus());
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(nullStatusCarer, booking));

        String missingAuthJson = """
                {
                  "carerId": "%s",
                  "organisationId": "%s",
                  "firstName": "Test",
                  "lastName": "Carer",
                  "grade": "RN",
                  "qualifications": ["BLS"],
                  "location": "London",
                  "maxTravelDistance": 50
                }
                """.formatted(carerId, ORG_A);
        EligibilityRulesEngine.CarerProjection missingAuthCarer =
                mapper.readValue(missingAuthJson, EligibilityRulesEngine.CarerProjection.class);
        assertEquals(WorkAuthorization.NONE, missingAuthCarer.getWorkAuthorization());
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(missingAuthCarer, booking));
    }
}
