package com.healthcare.staffing.shared.events.booking;

import com.healthcare.staffing.shared.util.LenientUtcInstantDeserializer;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class BookingCreated extends BookingEvent {
    @NotNull
    private UUID organisationId;

    @NotNull
    private UUID facilityId;

    @NotNull
    private String shift;

    @NotNull
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant startTime;

    @NotNull
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant endTime;

    @NotNull
    private String grade;

    @NotNull
    private BigDecimal hourlyRate;

    @NotNull
    private String location;

    private Double latitude;

    private Double longitude;

    private String specialRequirements;

    @NotNull
    private List<String> requiredQualifications;

    // Default constructor for Jackson
    public BookingCreated() {
        super();
    }

    public BookingCreated(UUID bookingId, UUID organisationId, UUID facilityId, String shift,
                         Instant startTime, Instant endTime,
                         String grade, BigDecimal hourlyRate, String location,
                         String specialRequirements, List<String> requiredQualifications,
                         long aggregateVersion, String actorId) {
        this(bookingId, organisationId, facilityId, shift, startTime, endTime, grade, hourlyRate,
                location, null, null, specialRequirements, requiredQualifications, aggregateVersion, actorId);
    }

    public BookingCreated(UUID bookingId, UUID organisationId, UUID facilityId, String shift,
                         Instant startTime, Instant endTime,
                         String grade, BigDecimal hourlyRate, String location,
                         Double latitude, Double longitude,
                         String specialRequirements, List<String> requiredQualifications,
                         long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.organisationId = organisationId;
        this.facilityId = facilityId;
        this.shift = shift;
        this.startTime = startTime;
        this.endTime = endTime;
        this.grade = grade;
        this.hourlyRate = hourlyRate;
        this.location = location;
        this.latitude = latitude;
        this.longitude = longitude;
        this.specialRequirements = specialRequirements;
        this.requiredQualifications = requiredQualifications;
    }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

    public UUID getFacilityId() { return facilityId; }
    public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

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

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

    public List<String> getRequiredQualifications() { return requiredQualifications; }
    public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }
}
