package com.healthcare.staffing.shared.events.booking;

import java.util.UUID;

public class BookingCompleted extends BookingEvent {
    private UUID assignedCarerId;

    // Default constructor for Jackson
    public BookingCompleted() {
        super();
    }

    public BookingCompleted(UUID bookingId, UUID assignedCarerId) {
        this(bookingId, assignedCarerId, null);
    }

    public BookingCompleted(UUID bookingId, UUID assignedCarerId, String actorId) {
        super(bookingId, "BookingCompleted", actorId);
        this.assignedCarerId = assignedCarerId;
    }

    public UUID getAssignedCarerId() {
        return assignedCarerId;
    }
}
