package com.healthcare.staffing.shared.dto;

import java.util.List;
import java.util.UUID;

/**
 * PII-minimised shift-candidate read projection DTO (PF-35 / #61, RM-15 / #53).
 * Excludes direct contact PII ({@code email}, {@code phone}) and raw {@code visaStatus};
 * authorised callers needing contact details query {@code carer-service} directly.
 */
public class EligibleCarerDto {
    private UUID carerId;
    private UUID organisationId;
    private String firstName;
    private String lastName;
    private String location;
    private String grade;
    private List<String> qualifications;
    private Integer maxTravelDistance;
    private Double distanceMiles;
    private boolean available;

    // Constructors
    public EligibleCarerDto() {}

    public EligibleCarerDto(UUID carerId, UUID organisationId, String firstName, String lastName,
                           String location, String grade, List<String> qualifications,
                           Integer maxTravelDistance, Double distanceMiles, boolean available) {
        this.carerId = carerId;
        this.organisationId = organisationId;
        this.firstName = firstName;
        this.lastName = lastName;
        this.location = location;
        this.grade = grade;
        this.qualifications = qualifications;
        this.maxTravelDistance = maxTravelDistance;
        this.distanceMiles = distanceMiles;
        this.available = available;
    }

    // Getters and Setters
    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

    public String getFirstName() { return firstName; }
    public void setFirstName(String firstName) { this.firstName = firstName; }

    public String getLastName() { return lastName; }
    public void setLastName(String lastName) { this.lastName = lastName; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getQualifications() { return qualifications; }
    public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

    public Integer getMaxTravelDistance() { return maxTravelDistance; }
    public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

    public Double getDistanceMiles() { return distanceMiles; }
    public void setDistanceMiles(Double distanceMiles) { this.distanceMiles = distanceMiles; }

    public boolean isAvailable() { return available; }
    public void setAvailable(boolean available) { this.available = available; }
}
