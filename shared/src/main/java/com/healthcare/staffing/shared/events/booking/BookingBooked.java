package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingBooked extends BookingEvent {
    @NotNull
    private UUID carerId;

    // Default constructor for Jackson
    public BookingBooked() {
        super();
    }

    public BookingBooked(UUID bookingId, UUID carerId, long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.carerId = carerId;
    }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }
}
