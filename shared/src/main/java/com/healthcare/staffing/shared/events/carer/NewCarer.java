package com.healthcare.staffing.shared.events.carer;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * v1 PII-minimised carer creation event (RM-21 / #29, PF-35 / #61, RM-15 / #53).
 * Excludes direct contact PII ({@code email}, {@code phone}) and raw {@code visaStatus},
 * carrying only the derived {@link WorkAuthorization} tier needed for eligibility matching.
 */
public class NewCarer extends CarerEvent {
    @NotNull
    private UUID organisationId;

    @NotNull
    private String firstName;

    @NotNull
    private String lastName;

    @NotNull
    private String location;

    @NotNull
    private String grade;

    @NotNull
    private List<String> qualifications;

    @NotNull
    private WorkAuthorization workAuthorization;

    private Integer maxTravelDistance;

    @NotNull
    private String status;

    // Default constructor for Jackson
    public NewCarer() {
        super();
    }

    public NewCarer(UUID carerId, UUID organisationId, String firstName, String lastName,
                   String location, String grade, List<String> qualifications,
                   WorkAuthorization workAuthorization, Integer maxTravelDistance, String status,
                   long aggregateVersion, String actorId) {
        super(carerId, aggregateVersion, actorId);
        this.organisationId = organisationId;
        this.firstName = firstName;
        this.lastName = lastName;
        this.location = location;
        this.grade = grade;
        this.qualifications = qualifications;
        this.workAuthorization = workAuthorization;
        this.maxTravelDistance = maxTravelDistance;
        this.status = status;
    }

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

    public WorkAuthorization getWorkAuthorization() { return workAuthorization; }
    public void setWorkAuthorization(WorkAuthorization workAuthorization) { this.workAuthorization = workAuthorization; }

    public Integer getMaxTravelDistance() { return maxTravelDistance; }
    public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
