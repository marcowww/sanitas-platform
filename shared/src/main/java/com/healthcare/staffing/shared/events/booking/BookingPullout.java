package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingPullout extends BookingEvent {
    @NotNull
    private UUID carerId;

    @NotNull
    private String pulloutReason;

    // Default constructor for Jackson
    public BookingPullout() {
        super();
    }

    public BookingPullout(UUID bookingId, UUID carerId, String pulloutReason,
                          long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.carerId = carerId;
        this.pulloutReason = pulloutReason;
    }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public String getPulloutReason() { return pulloutReason; }
    public void setPulloutReason(String pulloutReason) { this.pulloutReason = pulloutReason; }
}
