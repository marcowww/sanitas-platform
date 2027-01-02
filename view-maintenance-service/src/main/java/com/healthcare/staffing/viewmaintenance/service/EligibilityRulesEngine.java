package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.util.LenientUtcInstantDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.List;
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
    public static final int DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES =
            HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES;

    private final HardEligibilityEvaluator delegate;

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
        this.delegate = new HardEligibilityEvaluator(platformCatchmentRadiusMiles);
    }

    public int getPlatformCatchmentRadiusMiles() {
        return delegate.getPlatformCatchmentRadiusMiles();
    }

    /**
     * Convenience check for default advisory matching feeds when no schedule summary is supplied.
     */
    public boolean isCarerEligibleForBooking(CarerProjection carer, BookingProjection booking) {
        return evaluate(carer, CarerScheduleSummary.empty(), booking).isDefaultFeedMatch();
    }

    /**
     * Evaluates a carer and their committed schedule against a candidate booking under D-17.
     * Delegates directly to {@link HardEligibilityEvaluator} so advisory projections and
     * authoritative write-side checks run identical deterministic rules.
     */
    public EligibilityEvaluation evaluate(
            CarerProjection carer,
            CarerScheduleSummary schedule,
            BookingProjection booking) {
        HardEligibilityEvaluator.EligibilityEvaluation result = delegate.evaluate(
                toCandidateCarer(carer),
                toSharedSchedule(schedule),
                toCandidateShift(booking));
        return new EligibilityEvaluation(
                result.hardEligible(),
                result.hardAvailable(),
                result.softEligible(),
                result.softAvailable(),
                result.distanceMiles(),
                mapReasons(result.hardEligibilityReasons()),
                mapReasons(result.hardAvailabilityReasons()),
                mapReasons(result.softExclusionReasons()));
    }

    /**
     * Computes deterministic bird's-flight distance in statute miles using WGS84 Haversine when both
     * sides supply valid coordinates, {@code 0.0} when location labels match (case-insensitive trimmed),
     * or {@code null} when locations differ and coordinates are absent.
     */
    public Double calculateDistanceMiles(CarerProjection carer, BookingProjection booking) {
        return delegate.calculateDistanceMiles(toCandidateCarer(carer), toCandidateShift(booking));
    }

    private static HardEligibilityEvaluator.CandidateCarer toCandidateCarer(CarerProjection carer) {
        if (carer == null) {
            return null;
        }
        return new HardEligibilityEvaluator.CandidateCarer(
                carer.getCarerId(),
                carer.getOrganisationId(),
                carer.getGrade(),
                carer.getQualifications(),
                carer.getLocation(),
                carer.getLatitude(),
                carer.getLongitude(),
                carer.getWorkAuthorization(),
                carer.getMaxTravelDistance(),
                carer.getStatus());
    }

    private static HardEligibilityEvaluator.CandidateShift toCandidateShift(BookingProjection booking) {
        if (booking == null) {
            return null;
        }
        return new HardEligibilityEvaluator.CandidateShift(
                booking.getBookingId(),
                booking.getOrganisationId(),
                booking.getFacilityId(),
                booking.getGrade(),
                booking.getRequiredQualifications(),
                booking.getLocation(),
                booking.getLatitude(),
                booking.getLongitude(),
                booking.getStartTime(),
                booking.getEndTime(),
                booking.getStatus());
    }

    private static HardEligibilityEvaluator.CarerScheduleSummary toSharedSchedule(CarerScheduleSummary schedule) {
        if (schedule == null || schedule.bookedIntervals().isEmpty()) {
            return HardEligibilityEvaluator.CarerScheduleSummary.empty();
        }
        List<HardEligibilityEvaluator.ScheduledInterval> intervals = schedule.bookedIntervals().stream()
                .map(i -> i == null ? null
                        : new HardEligibilityEvaluator.ScheduledInterval(i.bookingId(), i.startTime(), i.endTime()))
                .toList();
        return new HardEligibilityEvaluator.CarerScheduleSummary(intervals);
    }

    private static List<ExclusionReason> mapReasons(List<HardEligibilityEvaluator.ExclusionReason> sharedReasons) {
        return sharedReasons.stream()
                .map(reason -> ExclusionReason.valueOf(reason.name()))
                .toList();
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
        private boolean openToCarers = true;
        private long openToCarersVersion = -1L;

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

        public boolean isOpenToCarers() { return openToCarers; }
        public void setOpenToCarers(boolean openToCarers) { this.openToCarers = openToCarers; }

        public long getOpenToCarersVersion() { return openToCarersVersion; }
        public void setOpenToCarersVersion(long openToCarersVersion) { this.openToCarersVersion = openToCarersVersion; }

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
