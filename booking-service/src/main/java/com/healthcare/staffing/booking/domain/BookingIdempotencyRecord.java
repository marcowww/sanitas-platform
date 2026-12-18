package com.healthcare.staffing.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "booking_idempotency_records")
public class BookingIdempotencyRecord implements Persistable<String> {

    @Id
    @Column(name = "idempotency_key", length = 128, nullable = false)
    private String idempotencyKey;

    @Column(name = "operation", length = 32, nullable = false)
    private String operation;

    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;

    @Column(name = "carer_id")
    private UUID carerId;

    @Column(name = "request_fingerprint", length = 256, nullable = false)
    private String requestFingerprint;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Transient
    private boolean isNew = true;

    public BookingIdempotencyRecord() {
    }

    public BookingIdempotencyRecord(String idempotencyKey, String operation, UUID bookingId,
                                    UUID carerId, String requestFingerprint) {
        this.idempotencyKey = idempotencyKey;
        this.operation = operation;
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.requestFingerprint = requestFingerprint;
        this.createdAt = LocalDateTime.now();
        this.isNew = true;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public String getId() {
        return idempotencyKey;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public boolean matches(String operation, UUID bookingId, UUID carerId, String fingerprint) {
        return Objects.equals(this.operation, operation)
                && Objects.equals(this.bookingId, bookingId)
                && Objects.equals(this.carerId, carerId)
                && Objects.equals(this.requestFingerprint, fingerprint);
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getOperation() {
        return operation;
    }

    public UUID getBookingId() {
        return bookingId;
    }

    public UUID getCarerId() {
        return carerId;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
