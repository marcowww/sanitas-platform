package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a competing pending invitation is superseded because the shift was booked (PF-15 / Q-04).
 * Intentionally omits the winning carer's ID and uses a fixed {@link InvitationSupersedeReason} code.
 */
public class InvitationSuperseded extends InvitationEvent {

    @NotNull
    private Instant supersededAt;

    @NotNull
    private InvitationSupersedeReason reasonCode;

    public InvitationSuperseded() {
        super();
    }

    public InvitationSuperseded(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            Instant supersededAt,
            InvitationSupersedeReason reasonCode,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.supersededAt = supersededAt;
        this.reasonCode = reasonCode;
    }

    public Instant getSupersededAt() { return supersededAt; }
    public void setSupersededAt(Instant supersededAt) { this.supersededAt = supersededAt; }

    public InvitationSupersedeReason getReasonCode() { return reasonCode; }
    public void setReasonCode(InvitationSupersedeReason reasonCode) { this.reasonCode = reasonCode; }
}
