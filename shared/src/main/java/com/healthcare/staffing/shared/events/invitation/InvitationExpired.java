package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted when a pending invitation passes its expiry timestamp and transitions to {@code EXPIRED} (PF-15).
 */
public class InvitationExpired extends InvitationEvent {

    @NotNull
    private Instant expiredAt;

    public InvitationExpired() {
        super();
    }

    public InvitationExpired(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            Instant expiredAt,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.expiredAt = expiredAt;
    }

    public Instant getExpiredAt() { return expiredAt; }
    public void setExpiredAt(Instant expiredAt) { this.expiredAt = expiredAt; }
}
