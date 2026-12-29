package com.healthcare.staffing.orchestration.dto;

import java.time.Instant;
import java.util.UUID;

public class BlockAvailabilityRequest {
    private UUID bookingId;
    private Instant startTime;
    private Instant endTime;
    private String blockedBy;

    public BlockAvailabilityRequest() {}

    public BlockAvailabilityRequest(UUID bookingId, Instant startTime, 
                                   Instant endTime, String blockedBy) {
        this.bookingId = bookingId;
        this.startTime = startTime;
        this.endTime = endTime;
        this.blockedBy = blockedBy;
    }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }

    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }

    public String getBlockedBy() { return blockedBy; }
    public void setBlockedBy(String blockedBy) { this.blockedBy = blockedBy; }
}
