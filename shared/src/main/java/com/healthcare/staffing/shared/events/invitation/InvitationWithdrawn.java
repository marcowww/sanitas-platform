package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a pending invitation is withdrawn by a facility manager/admin or automatically
 * withdrawn due to booking cancellation or material shift modification (PF-15).
 */
public class InvitationWithdrawn extends InvitationEvent {

    @NotNull
    private Instant withdrawnAt;

    private String reason;

    public InvitationWithdrawn() {
        super();
    }

    public InvitationWithdrawn(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            Instant withdrawnAt,
            String reason,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.withdrawnAt = withdrawnAt;
        this.reason = reason;
    }

    public Instant getWithdrawnAt() { return withdrawnAt; }
    public void setWithdrawnAt(Instant withdrawnAt) { this.withdrawnAt = withdrawnAt; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
