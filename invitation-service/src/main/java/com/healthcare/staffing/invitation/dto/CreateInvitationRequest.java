package com.healthcare.staffing.invitation.dto;

import com.healthcare.staffing.shared.util.StrictInstantDeserializer;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.UUID;

public class CreateInvitationRequest {

    @NotNull(message = "bookingId is required")
    private UUID bookingId;

    @NotNull(message = "carerId is required")
    private UUID carerId;

    @Size(max = 1000, message = "message must be at most 1000 characters")
    private String message;

    @JsonDeserialize(using = StrictInstantDeserializer.class)
    private Instant expiresAt;

    private Boolean declineWaiting;

    public CreateInvitationRequest() {
    }

    public CreateInvitationRequest(UUID bookingId, UUID carerId, String message, Instant expiresAt) {
        this(bookingId, carerId, message, expiresAt, null);
    }

    public CreateInvitationRequest(
            UUID bookingId, UUID carerId, String message, Instant expiresAt, Boolean declineWaiting) {
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.message = message;
        this.expiresAt = expiresAt;
        this.declineWaiting = declineWaiting;
    }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public Boolean getDeclineWaiting() { return declineWaiting; }
    public void setDeclineWaiting(Boolean declineWaiting) { this.declineWaiting = declineWaiting; }

    public boolean isDeclineWaiting() { return Boolean.TRUE.equals(declineWaiting); }
}
