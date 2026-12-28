package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class EligibilityRulesEngine {

    /**
     * Determines if a carer is eligible for a specific booking based on business rules
     */
    public boolean isCarerEligibleForBooking(CarerProjection carer, BookingProjection booking) {

        // Rule -1: Organisation isolation (PF-33 / #25) - fail closed on missing, nil, or mismatched org
        if (carer.getOrganisationId() == null
                || booking.getOrganisationId() == null
                || SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID.equals(carer.getOrganisationId())
                || !carer.getOrganisationId().equals(booking.getOrganisationId())) {
            return false;
        }

        // Rule 0: Only ACTIVE carers are eligible for shift assignment
        if (!"ACTIVE".equals(carer.getStatus())) {
            return false;
        }

        // Rule 1: Grade matching
        if (carer.getGrade() == null || !carer.getGrade().equals(booking.getGrade())) {
            return false;
        }

        // Rule 2: Qualifications - carer must have all required qualifications
        if (booking.getRequiredQualifications() != null && !booking.getRequiredQualifications().isEmpty()) {
            if (carer.getQualifications() == null ||
                !carer.getQualifications().containsAll(booking.getRequiredQualifications())) {
                return false;
            }
        }

        // Rule 3: Distance constraint
        double distance = calculateDistance(carer.getLocation(), booking.getLocation());
        if (carer.getMaxTravelDistance() != null && distance > carer.getMaxTravelDistance()) {
            return false;
        }

        // Rule 4: Derived work authorization tier (replaces raw visaStatus in projections; PF-35 / #61, RM-15 / #53)
        if (!isWorkAuthorizationValid(carer.getWorkAuthorization(), booking.getFacilityId())) {
            return false;
        }

        return true;
    }

    /**
     * Calculates distance between two locations (simplified placeholder; replacement tracked in RM-26 / #54)
     */
    private double calculateDistance(String location1, String location2) {
        if (location1 == null || location2 == null) {
            return Double.MAX_VALUE;
        }
        if (location1.equals(location2)) {
            return 0.0;
        }
        int hash1 = location1.hashCode();
        int hash2 = location2.hashCode();
        int combinedHash = Math.abs(hash1 ^ hash2);
        return (combinedHash % 1000) / 10.0;
    }

    /**
     * Validates derived work authorization tier against facility requirements (fails closed on null/NONE).
     */
    private boolean isWorkAuthorizationValid(WorkAuthorization workAuthorization, UUID facilityId) {
        if (workAuthorization == null) {
            return false;
        }
        return switch (workAuthorization) {
            case UNRESTRICTED -> true;
            case RESTRICTED -> !isRestrictedFacility(facilityId);
            case NONE -> false;
        };
    }

    /**
     * Checks if a facility has visa restrictions (mock placeholder tracked in RM-26 / #54)
     */
    private boolean isRestrictedFacility(UUID facilityId) {
        return facilityId != null && facilityId.toString().hashCode() % 10 == 0;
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
        private WorkAuthorization workAuthorization = WorkAuthorization.NONE;
        private Integer maxTravelDistance;
        private String status = "ACTIVE";

        public CarerProjection() {}

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName,
                             String grade, List<String> qualifications,
                             String location, WorkAuthorization workAuthorization, Integer maxTravelDistance) {
            this(carerId, organisationId, firstName, lastName, grade, qualifications,
                    location, workAuthorization, maxTravelDistance, "ACTIVE");
        }

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName,
                             String grade, List<String> qualifications,
                             String location, WorkAuthorization workAuthorization, Integer maxTravelDistance,
                             String status) {
            this.carerId = carerId;
            this.organisationId = organisationId;
            this.firstName = firstName;
            this.lastName = lastName;
            this.grade = grade;
            this.qualifications = qualifications;
            this.location = location;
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
        private String specialRequirements;
        private java.time.LocalDateTime startTime;
        private java.time.LocalDateTime endTime;
        private String status = "OPEN";
        private UUID assignedCarerId;

        public BookingProjection() {}

        public BookingProjection(UUID bookingId, UUID organisationId, UUID facilityId, String shift, String grade,
                               java.math.BigDecimal hourlyRate, List<String> requiredQualifications,
                               String location, String specialRequirements,
                               java.time.LocalDateTime startTime, java.time.LocalDateTime endTime) {
            this.bookingId = bookingId;
            this.organisationId = organisationId;
            this.facilityId = facilityId;
            this.shift = shift;
            this.grade = grade;
            this.hourlyRate = hourlyRate;
            this.requiredQualifications = requiredQualifications;
            this.location = location;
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

        public String getSpecialRequirements() { return specialRequirements; }
        public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

        public java.time.LocalDateTime getStartTime() { return startTime; }
        public void setStartTime(java.time.LocalDateTime startTime) { this.startTime = startTime; }

        public java.time.LocalDateTime getEndTime() { return endTime; }
        public void setEndTime(java.time.LocalDateTime endTime) { this.endTime = endTime; }
    }
}
