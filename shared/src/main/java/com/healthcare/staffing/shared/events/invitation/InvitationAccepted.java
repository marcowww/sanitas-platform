package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a carer accepts an invitation and the orchestrated shift assignment succeeds (PF-14).
 */
public class InvitationAccepted extends InvitationEvent {

    @NotNull
    private Instant respondedAt;

    public InvitationAccepted() {
        super();
    }

    public InvitationAccepted(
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
