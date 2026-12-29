package com.healthcare.staffing.shared.events.booking;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.shared.util.LenientUtcInstantDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Strongly-typed delta payload for {@link BookingModified} (RM-21 / #29).
 * Null fields indicate no change.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BookingChanges {
    private String shift;
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant startTime;
    @JsonDeserialize(using = LenientUtcInstantDeserializer.class)
    private Instant endTime;
    private BigDecimal hourlyRate;
    private String specialRequirements;
    private String location;
    private Double latitude;
    private Double longitude;
    private String grade;
    private List<String> requiredQualifications;

    public BookingChanges() {
    }

    public boolean isEmpty() {
        return shift == null
                && startTime == null
                && endTime == null
                && hourlyRate == null
                && specialRequirements == null
                && location == null
                && latitude == null
                && longitude == null
                && grade == null
                && requiredQualifications == null;
    }

    public String getShift() { return shift; }
    public void setShift(String shift) { this.shift = shift; }

    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }

    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }

    public BigDecimal getHourlyRate() { return hourlyRate; }
    public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getRequiredQualifications() { return requiredQualifications; }
    public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }
}
