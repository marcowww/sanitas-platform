package com.healthcare.staffing.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Keeps a shift closed to other carers while an invitation is unanswered (#80). A released lock stays
 * as a mark, so that a lock request that arrives late can't close the shift again.
 */
@Entity
@Table(name = "invitation_locks")
public class InvitationLock {

    @Id
    @Column(name = "invitation_id", nullable = false)
    private UUID invitationId;

    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;

    @Column(name = "carer_id", nullable = false)
    private UUID carerId;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected InvitationLock() {
    }

    private InvitationLock(UUID invitationId, UUID bookingId, UUID carerId, String actor, Instant now) {
        this.invitationId = invitationId;
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.createdBy = actor;
        this.createdAt = now;
    }

    public static InvitationLock active(
            UUID invitationId, UUID bookingId, UUID carerId, Instant expiresAt, String actor, Instant now) {
        InvitationLock lock = new InvitationLock(invitationId, bookingId, carerId, actor, now);
        lock.expiresAt = expiresAt;
        return lock;
    }

    public static InvitationLock alreadyReleased(
            UUID invitationId, UUID bookingId, UUID carerId, String actor, Instant now) {
        InvitationLock lock = new InvitationLock(invitationId, bookingId, carerId, actor, now);
        lock.releasedAt = now;
        return lock;
    }

    public void release(Instant now) {
        if (releasedAt == null) {
            releasedAt = now;
        }
    }

    public boolean isFor(UUID bookingId, UUID carerId) {
        return this.bookingId.equals(bookingId) && this.carerId.equals(carerId);
    }

    public UUID getInvitationId() { return invitationId; }
    public UUID getBookingId() { return bookingId; }
    public UUID getCarerId() { return carerId; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getReleasedAt() { return releasedAt; }
    public String getCreatedBy() { return createdBy; }
}
