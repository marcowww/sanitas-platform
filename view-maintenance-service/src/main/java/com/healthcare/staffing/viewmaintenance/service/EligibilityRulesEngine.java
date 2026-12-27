package com.healthcare.staffing.viewmaintenance.service;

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
        if (!carer.getGrade().equals(booking.getGrade())) {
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
        
        // Rule 4: Visa status constraints for certain facilities/locations
        if (!isVisaStatusValid(carer.getVisaStatus(), booking.getFacilityId())) {
            return false;
        }
        
        return true;
    }
    
    /**
     * Calculates distance between two locations (simplified implementation)
     * In a real system, this would use actual geolocation services
     */
    private double calculateDistance(String location1, String location2) {
        // Simplified distance calculation
        // In production, you would use actual coordinates and distance calculation
        if (location1.equals(location2)) {
            return 0.0;
        }
        
        // Deterministic mock distance calculation based on location names
        // Use hash codes to generate consistent distances for same location pairs
        int hash1 = location1.hashCode();
        int hash2 = location2.hashCode();
        int combinedHash = Math.abs(hash1 ^ hash2);
        return (combinedHash % 1000) / 10.0; // Distance between 0-100 miles, deterministic
    }
    
    /**
     * Validates visa status against facility requirements
     */
    private boolean isVisaStatusValid(String visaStatus, UUID facilityId) {
        // Simplified visa validation logic
        // In production, this would check facility-specific visa requirements
        
        if ("BRITISH_CITIZEN".equals(visaStatus) || "CITIZEN".equals(visaStatus) || "PERMANENT_RESIDENT".equals(visaStatus)) {
            return true; // Always valid
        }
        
        if ("WORK_VISA".equals(visaStatus)) {
            // Some facilities might not accept work visas
            return !isRestrictedFacility(facilityId);
        }
        
        return false; // Other visa statuses not accepted
    }
    
    /**
     * Checks if a facility has visa restrictions
     */
    private boolean isRestrictedFacility(UUID facilityId) {
        // Mock implementation - in production, this would be a configurable rule
        return facilityId.toString().hashCode() % 10 == 0; // 10% of facilities are restricted
    }
    
    // Supporting classes for projections
    public static class CarerProjection {
        private UUID carerId;
        private UUID organisationId;
        private String firstName;
        private String lastName;
        private String email;
        private String phone;
        private String grade;
        private List<String> qualifications;
        private String location;
        private String visaStatus;
        private Integer maxTravelDistance;
        private String status = "ACTIVE";
        
        // Constructors, getters, and setters
        public CarerProjection() {}
        
        public CarerProjection(UUID carerId, String firstName, String lastName, String email, String phone,
                             String grade, List<String> qualifications, 
                             String location, String visaStatus, Integer maxTravelDistance) {
            this(carerId, null, firstName, lastName, email, phone, grade, qualifications,
                    location, visaStatus, maxTravelDistance);
        }

        public CarerProjection(UUID carerId, UUID organisationId, String firstName, String lastName, String email, String phone,
                             String grade, List<String> qualifications,
                             String location, String visaStatus, Integer maxTravelDistance) {
            this.carerId = carerId;
            this.organisationId = organisationId;
            this.firstName = firstName;
            this.lastName = lastName;
            this.email = email;
            this.phone = phone;
            this.grade = grade;
            this.qualifications = qualifications;
            this.location = location;
            this.visaStatus = visaStatus;
            this.maxTravelDistance = maxTravelDistance;
        }
        
        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public UUID getOrganisationId() { return organisationId; }
        public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

        public String getFirstName() { return firstName; }
        public void setFirstName(String firstName) { this.firstName = firstName; }
        
        public String getLastName() { return lastName; }
        public void setLastName(String lastName) { this.lastName = lastName; }
        
        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }
        
        public String getPhone() { return phone; }
        public void setPhone(String phone) { this.phone = phone; }
        
        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }
        
        public List<String> getQualifications() { return qualifications; }
        public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }
        
        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }
        
        public String getVisaStatus() { return visaStatus; }
        public void setVisaStatus(String visaStatus) { this.visaStatus = visaStatus; }
        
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
        
        // Constructors, getters, and setters
        public BookingProjection() {}
        
        public BookingProjection(UUID bookingId, UUID facilityId, String shift, String grade, 
                               java.math.BigDecimal hourlyRate, List<String> requiredQualifications, 
                               String location, String specialRequirements,
                               java.time.LocalDateTime startTime, java.time.LocalDateTime endTime) {
            this(bookingId, null, facilityId, shift, grade, hourlyRate, requiredQualifications,
                    location, specialRequirements, startTime, endTime);
        }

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
