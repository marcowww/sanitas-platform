package com.healthcare.staffing.shared.events.carer;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Strongly-typed, PII-minimised delta payload for {@link CarerUpdated} (RM-21 / #29, PF-35 / #61, RM-15 / #53).
 * Null fields indicate no change. Direct contact PII ({@code email}, {@code phone}) and raw {@code visaStatus}
 * are intentionally excluded from Kafka events and Redis projections.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CarerChanges {
    private String firstName;
    private String lastName;
    private String location;
    private Double latitude;
    private Double longitude;
    private String grade;
    private List<String> qualifications;
    private WorkAuthorization workAuthorization;
    private Integer maxTravelDistance;
    private String status;

    public CarerChanges() {
    }

    public boolean isEmpty() {
        return firstName == null
                && lastName == null
                && location == null
                && latitude == null
                && longitude == null
                && grade == null
                && qualifications == null
                && workAuthorization == null
                && maxTravelDistance == null
                && status == null;
    }

    public String getFirstName() { return firstName; }
    public void setFirstName(String firstName) { this.firstName = firstName; }

    public String getLastName() { return lastName; }
    public void setLastName(String lastName) { this.lastName = lastName; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getQualifications() { return qualifications; }
    public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

    public WorkAuthorization getWorkAuthorization() { return workAuthorization; }
    public void setWorkAuthorization(WorkAuthorization workAuthorization) { this.workAuthorization = workAuthorization; }

    public Integer getMaxTravelDistance() { return maxTravelDistance; }
    public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
