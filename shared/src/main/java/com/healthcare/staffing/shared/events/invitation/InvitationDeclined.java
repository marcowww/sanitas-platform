package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a carer declines a pending invitation (PF-14 / Q-07).
 */
public class InvitationDeclined extends InvitationEvent {

    @NotNull
    private Instant respondedAt;

    private String declineReason;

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
            String declineReason,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.respondedAt = respondedAt;
        this.declineReason = declineReason;
    }

    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }

    public String getDeclineReason() { return declineReason; }
    public void setDeclineReason(String declineReason) { this.declineReason = declineReason; }
}
