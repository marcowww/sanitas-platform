package com.healthcare.staffing.shared.events.carer;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * v1 erasure event emitted when an organisation admin deletes a carer record so downstream
 * read projections purge all cached state for that carer (PF-35 / #61, RM-15 / #53).
 */
public class CarerDeleted extends CarerEvent {
    @NotNull
    private UUID organisationId;

    // Default constructor for Jackson
    public CarerDeleted() {
        super();
    }

    public CarerDeleted(UUID carerId, UUID organisationId, long aggregateVersion, String actorId) {
        super(carerId, aggregateVersion, actorId);
        this.organisationId = organisationId;
    }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }
}
