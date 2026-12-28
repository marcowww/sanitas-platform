package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingCancelled extends BookingEvent {
    @NotNull
    private String cancellationReason;
    
    @NotNull
    private String cancelledBy;

    private UUID previouslyAssignedCarerId;

    // Default constructor for Jackson
    public BookingCancelled() {
        super();
    }

    public BookingCancelled(UUID bookingId, String cancellationReason, String cancelledBy) {
        this(bookingId, cancellationReason, cancelledBy, null);
    }

    public BookingCancelled(UUID bookingId, String cancellationReason, String cancelledBy,
                            UUID previouslyAssignedCarerId) {
        super(bookingId, "BookingCancelled", cancelledBy);
        this.cancellationReason = cancellationReason;
        this.cancelledBy = cancelledBy;
        this.previouslyAssignedCarerId = previouslyAssignedCarerId;
    }

    public String getCancellationReason() { return cancellationReason; }
    public String getCancelledBy() { return cancelledBy; }
    public UUID getPreviouslyAssignedCarerId() { return previouslyAssignedCarerId; }
}
