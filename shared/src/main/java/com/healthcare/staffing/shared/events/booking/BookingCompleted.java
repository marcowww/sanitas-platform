package com.healthcare.staffing.shared.events.booking;

import java.util.UUID;

public class BookingCompleted extends BookingEvent {
    private UUID assignedCarerId;

    // Default constructor for Jackson
    public BookingCompleted() {
        super();
    }

    public BookingCompleted(UUID bookingId, UUID assignedCarerId, long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.assignedCarerId = assignedCarerId;
    }

    public UUID getAssignedCarerId() { return assignedCarerId; }
    public void setAssignedCarerId(UUID assignedCarerId) { this.assignedCarerId = assignedCarerId; }
}
