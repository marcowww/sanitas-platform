package com.healthcare.staffing.shared.eligibility;

import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.util.GeoCoordinates;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure, stateless, deterministic D-17 eligibility and availability evaluator shared across
 * advisory projections ({@code view-maintenance-service}) and authoritative write-side checks
 * ({@code invitation-service}, {@code booking-orchestration-service}).
 *
 * <p>Has zero Spring or persistence dependencies so it can be moved cleanly into a dedicated
 * {@code shared-eligibility} module in Phase 5 (ADR-0001).
 */
public final class HardEligibilityEvaluator {

    /** UK-first default platform catchment radius in statute miles. */
    public static final int DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES = 50;

    /** Sentinel UUID used for legacy pre-tenancy backfills; never valid for matching. */
    public static final UUID LEGACY_UNSCOPED_TENANT_ID = new UUID(0L, 0L);

    private final int platformCatchmentRadiusMiles;

    public HardEligibilityEvaluator() {
        this(DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES);
    }

    public HardEligibilityEvaluator(int platformCatchmentRadiusMiles) {
        if (platformCatchmentRadiusMiles <= 0) {
            throw new IllegalArgumentException("platformCatchmentRadiusMiles must be positive");
        }
        this.platformCatchmentRadiusMiles = platformCatchmentRadiusMiles;
    }

    public int getPlatformCatchmentRadiusMiles() {
        return platformCatchmentRadiusMiles;
    }

    /**
     * Evaluates a candidate carer and their committed schedule against a candidate shift under D-17.
     * Collects all exclusion reasons rather than short-circuiting so callers receive complete
     * structured diagnostics for both hard rejections and soft targeted-invite overrides.
     */
    public EligibilityEvaluation evaluate(
            CandidateCarer carer,
            CarerScheduleSummary schedule,
            CandidateShift shift) {
        List<ExclusionReason> hardEligibilityReasons = new ArrayList<>();
        List<ExclusionReason> hardAvailabilityReasons = new ArrayList<>();
        List<ExclusionReason> softExclusionReasons = new ArrayList<>();

        if (carer == null || shift == null) {
            hardEligibilityReasons.add(ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION);
            return new EligibilityEvaluation(
                    false, true, true, true, null,
                    hardEligibilityReasons, hardAvailabilityReasons, softExclusionReasons);
        }

        // 1. Organisation isolation (PF-33 / #25) — fail closed on missing, nil, or mismatched org
        if (carer.organisationId() == null
                || shift.organisationId() == null
                || LEGACY_UNSCOPED_TENANT_ID.equals(carer.organisationId())
                || !carer.organisationId().equals(shift.organisationId())) {
            hardEligibilityReasons.add(ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION);
        }

        // 2. Shift must be OPEN
        if (!shift.isOpen()) {
            hardEligibilityReasons.add(ExclusionReason.SHIFT_NOT_OPEN);
        }

        // 3. Only ACTIVE carers are eligible
        if (!"ACTIVE".equals(carer.status())) {
            hardEligibilityReasons.add(ExclusionReason.CARER_NOT_ACTIVE);
        }

        // 4. Clinical grade matching
        if (carer.grade() == null
                || carer.grade().isBlank()
                || shift.grade() == null
                || shift.grade().isBlank()
                || !carer.grade().equals(shift.grade())) {
            hardEligibilityReasons.add(ExclusionReason.GRADE_MISMATCH);
        }

        // 5. Mandatory qualifications — carer must hold all required qualifications
        if (!shift.requiredQualifications().isEmpty()
                && !carer.qualifications().containsAll(shift.requiredQualifications())) {
            hardEligibilityReasons.add(ExclusionReason.MISSING_REQUIRED_QUALIFICATIONS);
        }

        // 6. Derived work authorization tier (fail closed on null/NONE)
        if (!isWorkAuthorizationValid(carer.workAuthorization())) {
            hardEligibilityReasons.add(ExclusionReason.INSUFFICIENT_WORK_AUTHORIZATION);
        }

        // 7. Bird's-flight distance in miles against hard platform catchment and soft carer preference
        Double distanceMiles = calculateDistanceMiles(carer, shift);
        if (distanceMiles != null) {
            if (distanceMiles > platformCatchmentRadiusMiles) {
                hardEligibilityReasons.add(ExclusionReason.OUTSIDE_PLATFORM_CATCHMENT);
            } else if (carer.maxTravelDistance() != null && distanceMiles > carer.maxTravelDistance()) {
                softExclusionReasons.add(ExclusionReason.EXCEEDS_CARER_TRAVEL_RADIUS);
            }
        } else {
            softExclusionReasons.add(ExclusionReason.DISTANCE_UNAVAILABLE);
        }

        // 8. Hard availability — non-overlapping half-open [startTime, endTime) booked shift intervals
        if (hasBookedOverlap(schedule, shift)) {
            hardAvailabilityReasons.add(ExclusionReason.BOOKED_SHIFT_OVERLAP);
        }

        boolean hardEligible = hardEligibilityReasons.isEmpty();
        boolean hardAvailable = hardAvailabilityReasons.isEmpty();
        boolean softEligible = softExclusionReasons.isEmpty();
        boolean softAvailable = true;

        return new EligibilityEvaluation(
                hardEligible,
                hardAvailable,
                softEligible,
                softAvailable,
                distanceMiles,
                hardEligibilityReasons,
                hardAvailabilityReasons,
                softExclusionReasons);
    }

    /**
     * Computes deterministic bird's-flight distance in statute miles using WGS84 Haversine when both
     * sides supply valid coordinates, {@code 0.0} when location labels match (case-insensitive trimmed),
     * or {@code null} when locations differ and coordinates are absent.
     */
    public Double calculateDistanceMiles(CandidateCarer carer, CandidateShift shift) {
        if (carer == null || shift == null) {
            return null;
        }
        if (GeoCoordinates.isValidPair(carer.latitude(), carer.longitude())
                && GeoCoordinates.isValidPair(shift.latitude(), shift.longitude())) {
            return GeoCoordinates.haversineMiles(
                    carer.latitude(), carer.longitude(),
                    shift.latitude(), shift.longitude());
        }
        String carerLoc = carer.location();
        String shiftLoc = shift.location();
        if (carerLoc != null && !carerLoc.isBlank()
                && shiftLoc != null && !shiftLoc.isBlank()
                && carerLoc.trim().equalsIgnoreCase(shiftLoc.trim())) {
            return 0.0;
        }
        return null;
    }

    private static boolean isWorkAuthorizationValid(WorkAuthorization workAuthorization) {
        if (workAuthorization == null) {
            return false;
        }
        return switch (workAuthorization) {
            case UNRESTRICTED, RESTRICTED -> true;
            case NONE -> false;
        };
    }

    private static boolean hasBookedOverlap(CarerScheduleSummary schedule, CandidateShift shift) {
        if (schedule == null
                || schedule.bookedIntervals().isEmpty()
                || shift.startTime() == null
                || shift.endTime() == null) {
            return false;
        }
        for (ScheduledInterval interval : schedule.bookedIntervals()) {
            if (interval == null || interval.startTime() == null || interval.endTime() == null) {
                continue;
            }
            if (shift.bookingId() != null && Objects.equals(shift.bookingId(), interval.bookingId())) {
                continue;
            }
            // Half-open [start, end): back-to-back shifts (end1 == start2) do not overlap
            if (shift.startTime().isBefore(interval.endTime())
                    && interval.startTime().isBefore(shift.endTime())) {
                return true;
            }
        }
        return false;
    }

    public enum ExclusionTier {
        HARD_ELIGIBILITY,
        HARD_AVAILABILITY,
        SOFT_PREFERENCE,
        SOFT_AVAILABILITY
    }

    public enum ExclusionReason {
        MISSING_OR_MISMATCHED_ORGANISATION(ExclusionTier.HARD_ELIGIBILITY),
        SHIFT_NOT_OPEN(ExclusionTier.HARD_ELIGIBILITY),
        CARER_NOT_ACTIVE(ExclusionTier.HARD_ELIGIBILITY),
        GRADE_MISMATCH(ExclusionTier.HARD_ELIGIBILITY),
        MISSING_REQUIRED_QUALIFICATIONS(ExclusionTier.HARD_ELIGIBILITY),
        INSUFFICIENT_WORK_AUTHORIZATION(ExclusionTier.HARD_ELIGIBILITY),
        OUTSIDE_PLATFORM_CATCHMENT(ExclusionTier.HARD_ELIGIBILITY),
        BOOKED_SHIFT_OVERLAP(ExclusionTier.HARD_AVAILABILITY),
        EXCEEDS_CARER_TRAVEL_RADIUS(ExclusionTier.SOFT_PREFERENCE),
        DISTANCE_UNAVAILABLE(ExclusionTier.SOFT_PREFERENCE),
        CARER_DECLARED_UNAVAILABLE(ExclusionTier.SOFT_AVAILABILITY);

        private final ExclusionTier tier;

        ExclusionReason(ExclusionTier tier) {
            this.tier = tier;
        }

        public ExclusionTier tier() {
            return tier;
        }
    }

    public record CandidateCarer(
            UUID carerId,
            UUID organisationId,
            String grade,
            List<String> qualifications,
            String location,
            Double latitude,
            Double longitude,
            WorkAuthorization workAuthorization,
            Integer maxTravelDistance,
            String status
    ) {
        public CandidateCarer {
            qualifications = qualifications == null ? List.of() : List.copyOf(qualifications);
            workAuthorization = workAuthorization != null ? workAuthorization : WorkAuthorization.NONE;
        }
    }

    public record CandidateShift(
            UUID bookingId,
            UUID organisationId,
            UUID facilityId,
            String grade,
            List<String> requiredQualifications,
            String location,
            Double latitude,
            Double longitude,
            Instant startTime,
            Instant endTime,
            String status
    ) {
        public CandidateShift {
            requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
        }

        public boolean isOpen() {
            return "OPEN".equals(status);
        }
    }

    public record ScheduledInterval(UUID bookingId, Instant startTime, Instant endTime) {
    }

    public record CarerScheduleSummary(List<ScheduledInterval> bookedIntervals) {
        public CarerScheduleSummary {
            bookedIntervals = bookedIntervals == null ? List.of() : List.copyOf(bookedIntervals);
        }

        public static CarerScheduleSummary empty() {
            return new CarerScheduleSummary(List.of());
        }
    }

    public record EligibilityEvaluation(
            boolean hardEligible,
            boolean hardAvailable,
            boolean softEligible,
            boolean softAvailable,
            Double distanceMiles,
            List<ExclusionReason> hardEligibilityReasons,
            List<ExclusionReason> hardAvailabilityReasons,
            List<ExclusionReason> softExclusionReasons
    ) {
        public EligibilityEvaluation {
            hardEligibilityReasons = hardEligibilityReasons == null ? List.of() : List.copyOf(hardEligibilityReasons);
            hardAvailabilityReasons = hardAvailabilityReasons == null ? List.of() : List.copyOf(hardAvailabilityReasons);
            softExclusionReasons = softExclusionReasons == null ? List.of() : List.copyOf(softExclusionReasons);
        }

        /** Authoritative assignment permission: hard compliance and hard availability both satisfied. */
        public boolean canAssign() {
            return hardEligible && hardAvailable;
        }

        /** Targeted preferred-carer invite eligibility (PF-53/PF-54): hard axes satisfied; soft reasons inspectable. */
        public boolean isTargetedInviteCandidate() {
            return hardEligible && hardAvailable;
        }

        /** Default advisory feed match: all hard and soft axes satisfied. */
        public boolean isDefaultFeedMatch() {
            return hardEligible && hardAvailable && softEligible && softAvailable;
        }
    }
}
