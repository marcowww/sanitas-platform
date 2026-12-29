package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Versioned v1 envelope for all invitation domain events (PF-11 / PF-26 / RM-21).
 * Carries {@code schemaVersion}, {@code eventId}, UTC {@code occurredAt}, tenancy/aggregate IDs,
 * {@code aggregateVersion}, and authenticated {@code actorId}; {@link #toString()} is redacted
 * to avoid logging free-text messages or personal data.
 */
public abstract class InvitationEvent {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private int schemaVersion;

    @NotNull
    private String eventId;

    @NotNull
    private Instant occurredAt;

    @NotNull
    private UUID invitationId;

    @NotNull
    private UUID bookingId;

    @NotNull
    private UUID carerId;

    @NotNull
    private UUID organisationId;

    @NotNull
    private UUID facilityId;

    private long aggregateVersion;

    private String actorId;

    // Default constructor for Jackson (leaves schemaVersion=0 so unversioned payloads fail closed)
    protected InvitationEvent() {
    }

    protected InvitationEvent(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            long aggregateVersion,
            String actorId) {
        this.schemaVersion = CURRENT_SCHEMA_VERSION;
        this.eventId = UUID.randomUUID().toString();
        this.occurredAt = Instant.now();
        this.invitationId = invitationId;
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.organisationId = organisationId;
        this.facilityId = facilityId;
        this.aggregateVersion = aggregateVersion;
        this.actorId = actorId;
    }

    public int getSchemaVersion() { return schemaVersion; }
    public void setSchemaVersion(int schemaVersion) { this.schemaVersion = schemaVersion; }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }

    public UUID getInvitationId() { return invitationId; }
    public void setInvitationId(UUID invitationId) { this.invitationId = invitationId; }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

    public UUID getFacilityId() { return facilityId; }
    public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

    public long getAggregateVersion() { return aggregateVersion; }
    public void setAggregateVersion(long aggregateVersion) { this.aggregateVersion = aggregateVersion; }

    public String getActorId() { return actorId; }
    public void setActorId(String actorId) { this.actorId = actorId; }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[eventId=" + eventId + ", v" + schemaVersion + "]";
    }
}
