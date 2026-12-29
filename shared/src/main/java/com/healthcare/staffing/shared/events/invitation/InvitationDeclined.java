package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a carer declines a pending invitation (PF-14 / Q-07).
 * Intentionally omits free-text carer decline notes from Kafka payloads to avoid replicating
 * personal or health data; facilities read optional decline reasons via the REST API.
 */
public class InvitationDeclined extends InvitationEvent {

    @NotNull
    private Instant respondedAt;

    public InvitationDeclined() {
        super();
    }

    public InvitationDeclined(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            Instant respondedAt,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.respondedAt = respondedAt;
    }

    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
}
