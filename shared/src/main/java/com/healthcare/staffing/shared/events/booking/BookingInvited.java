package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingInvited extends BookingEvent {
    @NotNull
    private UUID carerId;

    @NotNull
    private String invitedBy;

    public BookingInvited() {
        super();
    }

    public BookingInvited(UUID bookingId, UUID carerId, String invitedBy) {
        super(bookingId, "BookingInvited");
        this.carerId = carerId;
        this.invitedBy = invitedBy;
    }

    public UUID getCarerId() { return carerId; }
    public String getInvitedBy() { return invitedBy; }
}
