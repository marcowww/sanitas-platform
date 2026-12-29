package com.healthcare.staffing.shared.dto;

import com.healthcare.staffing.shared.util.LenientUtcInstantDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class EligibleShiftDto {
    private UUID bookingId;
    private UUID organisationId;
    private UUID facilityId;
    private String facilityName;
    private String shift;
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant startTime;
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant endTime;
    private String grade;
    private BigDecimal hourlyRate;
    private String location;
    private String specialRequirements;
    private List<String> requiredQualifications;
    private String status;
    private Double distanceMiles;

    // Constructors
    public EligibleShiftDto() {}

    public EligibleShiftDto(UUID bookingId, UUID facilityId, String facilityName, String shift,
                           Instant startTime, Instant endTime, String grade,
                           BigDecimal hourlyRate, String location, String specialRequirements,
                           List<String> requiredQualifications, String status, Double distanceMiles) {
        this(bookingId, null, facilityId, facilityName, shift, startTime, endTime, grade,
                hourlyRate, location, specialRequirements, requiredQualifications, status, distanceMiles);
    }

    public EligibleShiftDto(UUID bookingId, UUID organisationId, UUID facilityId, String facilityName, String shift,
                           Instant startTime, Instant endTime, String grade,
                           BigDecimal hourlyRate, String location, String specialRequirements,
                           List<String> requiredQualifications, String status, Double distanceMiles) {
        this.bookingId = bookingId;
        this.organisationId = organisationId;
        this.facilityId = facilityId;
        this.facilityName = facilityName;
        this.shift = shift;
        this.startTime = startTime;
        this.endTime = endTime;
        this.grade = grade;
        this.hourlyRate = hourlyRate;
        this.location = location;
        this.specialRequirements = specialRequirements;
        this.requiredQualifications = requiredQualifications;
        this.status = status;
        this.distanceMiles = distanceMiles;
    }

    // Getters and Setters
    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

    public UUID getFacilityId() { return facilityId; }
    public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

    public String getFacilityName() { return facilityName; }
    public void setFacilityName(String facilityName) { this.facilityName = facilityName; }

    public String getShift() { return shift; }
    public void setShift(String shift) { this.shift = shift; }

    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }

    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public BigDecimal getHourlyRate() { return hourlyRate; }
    public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

    public List<String> getRequiredQualifications() { return requiredQualifications; }
    public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Double getDistanceMiles() { return distanceMiles; }
    public void setDistanceMiles(Double distanceMiles) { this.distanceMiles = distanceMiles; }
}
