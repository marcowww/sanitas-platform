package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a pending invitation is withdrawn by a facility manager/admin or automatically
 * withdrawn due to booking cancellation or material shift modification (PF-15).
 * Uses a fixed {@link InvitationWithdrawalReason} code rather than free text to avoid replicating PII.
 */
public class InvitationWithdrawn extends InvitationEvent {

    @NotNull
    private Instant withdrawnAt;

    @NotNull
    private InvitationWithdrawalReason reasonCode;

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
            InvitationWithdrawalReason reasonCode,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.withdrawnAt = withdrawnAt;
        this.reasonCode = reasonCode;
    }

    public Instant getWithdrawnAt() { return withdrawnAt; }
    public void setWithdrawnAt(Instant withdrawnAt) { this.withdrawnAt = withdrawnAt; }

    public InvitationWithdrawalReason getReasonCode() { return reasonCode; }
    public void setReasonCode(InvitationWithdrawalReason reasonCode) { this.reasonCode = reasonCode; }
}
