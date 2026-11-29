package com.healthcare.staffing.orchestration.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class InviteCarerRequest {
    @NotNull
    private UUID bookingId;

    @NotNull
    private UUID carerId;

    @NotNull
    private String invitedBy;

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public String getInvitedBy() { return invitedBy; }
    public void setInvitedBy(String invitedBy) { this.invitedBy = invitedBy; }
}
