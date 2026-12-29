package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.GeoCoordinates;
import com.healthcare.staffing.shared.util.LenientUtcInstantDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure, deterministic D-17 eligibility and availability evaluator (RM-26 / #54).
 *
 * <p>Separates candidate evaluation into orthogonal hard and soft tiers:
 * <ul>
 *   <li><b>Hard Eligibility (Compliance &amp; Platform Catchment):</b> organisation isolation,
 *       OPEN shift status, ACTIVE carer status, grade, mandatory qualifications, work
 *       authorization tier, and the platform-wide catchment radius in miles.</li>
 *   <li><b>Hard Availability (Committed Schedule):</b> non-overlapping half-open
 *       {@code [startTime, endTime)} booked shift intervals.</li>
 *   <li><b>Soft Preferences &amp; Soft Availability:</b> carer-narrowed {@code maxTravelDistance}
 *       (within the platform catchment) and missing coordinates across different locations
 *       ({@code DISTANCE_UNAVAILABLE}). Carer-declared unavailable days ({@code PF-23}) plug
 *       into {@code softAvailable} in Phase 5.</li>
 * </ul>
 *
 * <p>Designed to accept {@code (CarerProjection, CarerScheduleSummary, BookingProjection)} so
 * the future {@code shared-eligibility} library (ADR-0001 Phase 5) can execute identical rules
 * on both advisory projections and authoritative write-side revalidation.
 */
@Service
public class EligibilityRulesEngine {

    /** UK-first default platform catchment radius in statute miles (configurable via env var). */
    public static final int DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES = 50;

    private final int platformCatchmentRadiusMiles;

    public EligibilityRulesEngine() {
        this(DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES);
    }

    @Autowired
    public EligibilityRulesEngine(
            @Value("${sanitas.matching.platform-catchment-radius-miles:" + DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES + "}")
            int platformCatchmentRadiusMiles) {
        if (platformCatchmentRadiusMiles <= 0) {
            throw new IllegalArgumentException("sanitas.matching.platform-catchment-radius-miles must be positive");
        }
        this.platformCatchmentRadiusMiles = platformCatchmentRadiusMiles;
    }

    public int getPlatformCatchmentRadiusMiles() {
        return platformCatchmentRadiusMiles;
    }

    /**
     * Convenience check for default advisory matching feeds when no schedule summary is supplied.
     */
    public boolean isCarerEligibleForBooking(CarerProjection carer, BookingProjection booking) {
        return evaluate(carer, CarerScheduleSummary.empty(), booking).isDefaultFeedMatch();
    }

    /**
     * Evaluates a carer and their committed schedule against a candidate booking under D-17.
     * Collects all exclusion reasons rather than short-circuiting so callers and future targeted
     * invitation lookups ({@code PF-53}/{@code PF-54}) receive complete structured diagnostics.
     */
    public EligibilityEvaluation evaluate(
            CarerProjection carer,
            CarerScheduleSummary schedule,
            BookingProjection booking) {
        List<ExclusionReason> hardEligibilityReasons = new ArrayList<>();
        List<ExclusionReason> hardAvailabilityReasons = new ArrayList<>();
        List<ExclusionReason> softExclusionReasons = new ArrayList<>();

        if (carer == null || booking == null) {
            hardEligibilityReasons.add(ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION);
            return new EligibilityEvaluation(
                    false, true, true, true, null,
                    hardEligibilityReasons, hardAvailabilityReasons, softExclusionReasons);
        }

        // 1. Organisation isolation (PF-33 / #25) — fail closed on missing, nil, or mismatched org
        if (carer.getOrganisationId() == null
                || booking.getOrganisationId() == null
                || SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID.equals(carer.getOrganisationId())
                || !carer.getOrganisationId().equals(booking.getOrganisationId())) {
            hardEligibilityReasons.add(ExclusionReason.MISSING_OR_MISMATCHED_ORGANISATION);
        }

        // 2. Shift must be OPEN
        if (!booking.isOpen()) {
            hardEligibilityReasons.add(ExclusionReason.SHIFT_NOT_OPEN);
        }

        // 3. Only ACTIVE carers are eligible
        if (!"ACTIVE".equals(carer.getStatus())) {
            hardEligibilityReasons.add(ExclusionReason.CARER_NOT_ACTIVE);
        }

        // 4. Clinical grade matching
        if (carer.getGrade() == null
                || carer.getGrade().isBlank()
                || booking.getGrade() == null
                || booking.getGrade().isBlank()
                || !carer.getGrade().equals(booking.getGrade())) {
            hardEligibilityReasons.add(ExclusionReason.GRADE_MISMATCH);
        }

        // 5. Mandatory qualifications — carer must hold all required qualifications
        if (booking.getRequiredQualifications() != null && !booking.getRequiredQualifications().isEmpty()) {
            if (carer.getQualifications() == null
                    || !carer.getQualifications().containsAll(booking.getRequiredQualifications())) {
                hardEligibilityReasons.add(ExclusionReason.MISSING_REQUIRED_QUALIFICATIONS);
            }
        }

        // 6. Derived work authorization tier (fail closed on null/NONE; no hash-based facility mocks)
        // Facility-specific sponsorship rules and UK Student visa weekly hour caps land in Phase 3/5 (PF-01, PF-22, PF-51).
        if (!isWorkAuthorizationValid(carer.getWorkAuthorization())) {
            hardEligibilityReasons.add(ExclusionReason.INSUFFICIENT_WORK_AUTHORIZATION);
        }

        // 7. Bird's-flight distance in miles against hard platform catchment and soft carer preference
        Double distanceMiles = calculateDistanceMiles(carer, booking);
        if (distanceMiles != null) {
            if (distanceMiles > platformCatchmentRadiusMiles) {
                hardEligibilityReasons.add(ExclusionReason.OUTSIDE_PLATFORM_CATCHMENT);
            } else if (carer.getMaxTravelDistance() != null && distanceMiles > carer.getMaxTravelDistance()) {
                softExclusionReasons.add(ExclusionReason.EXCEEDS_CARER_TRAVEL_RADIUS);
            }
        } else {
            softExclusionReasons.add(ExclusionReason.DISTANCE_UNAVAILABLE);
        }

        // 8. Hard availability — non-overlapping half-open [startTime, endTime) booked shift intervals
        if (hasBookedOverlap(schedule, booking)) {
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
     * or {@code null} when locations differ and coordinates are absent. Never throws NPE or invents
     * hash-based/random distances.
     */
    public Double calculateDistanceMiles(CarerProjection carer, BookingProjection booking) {
        if (carer == null || booking == null) {
            return null;
        }
        if (GeoCoordinates.isValidPair(carer.getLatitude(), carer.getLongitude())
                && GeoCoordinates.isValidPair(booking.getLatitude(), booking.getLongitude())) {
            return GeoCoordinates.haversineMiles(
                    carer.getLatitude(), carer.getLongitude(),
                    booking.getLatitude(), booking.getLongitude());
        }
        String carerLoc = carer.getLocation();
        String bookingLoc = booking.getLocation();
        if (carerLoc != null && !carerLoc.isBlank()
                && bookingLoc != null && !bookingLoc.isBlank()
                && carerLoc.trim().equalsIgnoreCase(bookingLoc.trim())) {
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

    private static boolean hasBookedOverlap(CarerScheduleSummary schedule, BookingProjection booking) {
        if (schedule == null
                || schedule.bookedIntervals().isEmpty()
                || booking.getStartTime() == null
                || booking.getEndTime() == null) {
            return false;
        }
        for (ScheduledInterval interval : schedule.bookedIntervals()) {
            if (interval == null || interval.startTime() == null || interval.endTime() == null) {
                continue;
            }
            if (booking.getBookingId() != null && Objects.equals(booking.getBookingId(), interval.bookingId())) {
                continue;
            }
            // Half-open [start, end): back-to-back shifts (end1 == start2) do not overlap
            if (booking.getStartTime().isBefore(interval.endTime())
                    && interval.startTime().isBefore(booking.getEndTime())) {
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

    /**
     * PII-minimised carer projection stored in Redis ({@code CarerData:{carerId}}).
     * Excludes direct contact PII ({@code email}, {@code phone}) and raw {@code visaStatus}.
     */
    public static class CarerProjection {
        private UUID carerId;
        private UUID organisationId;
        private String firstName;
        private String lastName;
        private String grade;
        private List<String> qualifications;
        private String location;
        private Double latitude;
        private Double longitude;
        private WorkAuthorization workAuthorization = WorkAuthorization.NONE;
        private Integer maxTravelDistance;
        private String status = "ACTIVE";

        public CarerProjection() {}

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName,
                             String grade, List<String> qualifications,
                             String location, WorkAuthorization workAuthorization, Integer maxTravelDistance) {
            this(carerId, organisationId, firstName, lastName, grade, qualifications,
                    location, null, null, workAuthorization, maxTravelDistance, "ACTIVE");
        }

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName,
                             String grade, List<String> qualifications,
                             String location, WorkAuthorization workAuthorization, Integer maxTravelDistance,
                             String status) {
            this(carerId, organisationId, firstName, lastName, grade, qualifications,
                    location, null, null, workAuthorization, maxTravelDistance, status);
        }

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName,
                             String grade, List<String> qualifications,
                             String location, Double latitude, Double longitude,
                             WorkAuthorization workAuthorization, Integer maxTravelDistance,
                             String status) {
            this.carerId = carerId;
            this.organisationId = organisationId;
            this.firstName = firstName;
            this.lastName = lastName;
            this.grade = grade;
            this.qualifications = qualifications;
            this.location = location;
            this.latitude = latitude;
            this.longitude = longitude;
            this.workAuthorization = workAuthorization != null ? workAuthorization : WorkAuthorization.NONE;
            this.maxTravelDistance = maxTravelDistance;
            this.status = status;
        }

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public UUID getOrganisationId() { return organisationId; }
        public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

        public String getFirstName() { return firstName; }
        public void setFirstName(String firstName) { this.firstName = firstName; }

        public String getLastName() { return lastName; }
        public void setLastName(String lastName) { this.lastName = lastName; }

        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }

        public List<String> getQualifications() { return qualifications; }
        public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }

        public Double getLatitude() { return latitude; }
        public void setLatitude(Double latitude) { this.latitude = latitude; }

        public Double getLongitude() { return longitude; }
        public void setLongitude(Double longitude) { this.longitude = longitude; }

        public WorkAuthorization getWorkAuthorization() { return workAuthorization; }
        public void setWorkAuthorization(WorkAuthorization workAuthorization) { this.workAuthorization = workAuthorization; }

        public Integer getMaxTravelDistance() { return maxTravelDistance; }
        public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
    }

    public static class BookingProjection {
        private UUID bookingId;
        private UUID organisationId;
        private UUID facilityId;
        private String shift;
        private String grade;
        private java.math.BigDecimal hourlyRate;
        private List<String> requiredQualifications;
        private String location;
        private Double latitude;
        private Double longitude;
        private String specialRequirements;
        @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
        private Instant startTime;
        @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
        private Instant endTime;
        private String status = "OPEN";
        private UUID assignedCarerId;

        public BookingProjection() {}

        public BookingProjection(UUID bookingId, UUID organisationId, UUID facilityId, String shift, String grade,
                               java.math.BigDecimal hourlyRate, List<String> requiredQualifications,
                               String location, String specialRequirements,
                               Instant startTime, Instant endTime) {
            this(bookingId, organisationId, facilityId, shift, grade, hourlyRate, requiredQualifications,
                    location, null, null, specialRequirements, startTime, endTime);
        }

        public BookingProjection(UUID bookingId, UUID organisationId, UUID facilityId, String shift, String grade,
                               java.math.BigDecimal hourlyRate, List<String> requiredQualifications,
                               String location, Double latitude, Double longitude, String specialRequirements,
                               Instant startTime, Instant endTime) {
            this.bookingId = bookingId;
            this.organisationId = organisationId;
            this.facilityId = facilityId;
            this.shift = shift;
            this.grade = grade;
            this.hourlyRate = hourlyRate;
            this.requiredQualifications = requiredQualifications;
            this.location = location;
            this.latitude = latitude;
            this.longitude = longitude;
            this.specialRequirements = specialRequirements;
            this.startTime = startTime;
            this.endTime = endTime;
        }

        public boolean isOpen() {
            return "OPEN".equals(status);
        }

        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }

        public UUID getAssignedCarerId() { return assignedCarerId; }
        public void setAssignedCarerId(UUID assignedCarerId) { this.assignedCarerId = assignedCarerId; }

        public UUID getBookingId() { return bookingId; }
        public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

        public UUID getOrganisationId() { return organisationId; }
        public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

        public UUID getFacilityId() { return facilityId; }
        public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

        public String getShift() { return shift; }
        public void setShift(String shift) { this.shift = shift; }

        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }

        public java.math.BigDecimal getHourlyRate() { return hourlyRate; }
        public void setHourlyRate(java.math.BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

        public List<String> getRequiredQualifications() { return requiredQualifications; }
        public void setRequiredQualifications(List<String> requiredQualifications) {
            this.requiredQualifications = requiredQualifications;
        }

        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }

        public Double getLatitude() { return latitude; }
        public void setLatitude(Double latitude) { this.latitude = latitude; }

        public Double getLongitude() { return longitude; }
        public void setLongitude(Double longitude) { this.longitude = longitude; }

        public String getSpecialRequirements() { return specialRequirements; }
        public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

        public Instant getStartTime() { return startTime; }
        public void setStartTime(Instant startTime) { this.startTime = startTime; }

        public Instant getEndTime() { return endTime; }
        public void setEndTime(Instant endTime) { this.endTime = endTime; }
    }
}
