package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a competing pending invitation is superseded because the shift was booked (PF-15 / Q-04).
 * Intentionally omits the winning carer's ID so losing-carer consumers never receive another carer's identity.
 */
public class InvitationSuperseded extends InvitationEvent {

    @NotNull
    private Instant supersededAt;

    private String reason;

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
            String reason,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.supersededAt = supersededAt;
        this.reason = reason;
    }

    public Instant getSupersededAt() { return supersededAt; }
    public void setSupersededAt(Instant supersededAt) { this.supersededAt = supersededAt; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
