package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingCancelled extends BookingEvent {
    @NotNull
    private String cancellationReason;

    private UUID previouslyAssignedCarerId;

    // Default constructor for Jackson
    public BookingCancelled() {
        super();
    }

    public BookingCancelled(UUID bookingId, String cancellationReason, UUID previouslyAssignedCarerId,
                            long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.cancellationReason = cancellationReason;
        this.previouslyAssignedCarerId = previouslyAssignedCarerId;
    }

    public String getCancellationReason() { return cancellationReason; }
    public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }

    public UUID getPreviouslyAssignedCarerId() { return previouslyAssignedCarerId; }
    public void setPreviouslyAssignedCarerId(UUID previouslyAssignedCarerId) { this.previouslyAssignedCarerId = previouslyAssignedCarerId; }
}
