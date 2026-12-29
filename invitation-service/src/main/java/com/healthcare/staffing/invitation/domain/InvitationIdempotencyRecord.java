package com.healthcare.staffing.invitation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "invitation_idempotency_records")
public class InvitationIdempotencyRecord {

    @Id
    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "operation", nullable = false, length = 32)
    private String operation;

    @Column(name = "invitation_id", nullable = false)
    private UUID invitationId;

    @Column(name = "request_fingerprint", nullable = false, length = 255)
    private String requestFingerprint;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected InvitationIdempotencyRecord() {
    }

    public InvitationIdempotencyRecord(
            String idempotencyKey,
            String operation,
            UUID invitationId,
            String requestFingerprint,
            Instant createdAt) {
        this.idempotencyKey = idempotencyKey;
        this.operation = operation;
        this.invitationId = invitationId;
        this.requestFingerprint = requestFingerprint;
        this.createdAt = createdAt;
    }

    public String getIdempotencyKey() { return idempotencyKey; }
    public String getOperation() { return operation; }
    public UUID getInvitationId() { return invitationId; }
    public String getRequestFingerprint() { return requestFingerprint; }
    public Instant getCreatedAt() { return createdAt; }

    public boolean matches(String expectedOperation, String expectedFingerprint) {
        return Objects.equals(operation, expectedOperation)
                && Objects.equals(requestFingerprint, expectedFingerprint);
    }
}
