package com.healthcare.staffing.shared.events.invitation;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Emitted when a facility creates a pending shift invitation for a carer (PF-12 / PF-53).
 * Intentionally excludes free-text invitation messages from Kafka payloads to avoid replicating
 * incidental personal data.
 */
public class InvitationCreated extends InvitationEvent {

    @NotNull
    private Instant expiresAt;

    private List<String> softExclusionReasons;

    public InvitationCreated() {
        super();
    }

    public InvitationCreated(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            UUID organisationId,
            UUID facilityId,
            Instant expiresAt,
            List<String> softExclusionReasons,
            long aggregateVersion,
            String actorId) {
        super(invitationId, bookingId, carerId, organisationId, facilityId, aggregateVersion, actorId);
        this.expiresAt = expiresAt;
        this.softExclusionReasons = softExclusionReasons == null ? List.of() : List.copyOf(softExclusionReasons);
    }

    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public List<String> getSoftExclusionReasons() { return softExclusionReasons; }
    public void setSoftExclusionReasons(List<String> softExclusionReasons) {
        this.softExclusionReasons = softExclusionReasons == null ? List.of() : List.copyOf(softExclusionReasons);
    }
}
