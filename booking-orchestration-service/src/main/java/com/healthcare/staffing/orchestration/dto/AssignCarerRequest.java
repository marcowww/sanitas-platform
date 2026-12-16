package com.healthcare.staffing.orchestration.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.UUID;

public class AssignCarerRequest {
    
    @NotNull(message = "bookingId is required")
    private UUID bookingId;
    
    @NotNull(message = "carerId is required")
    private UUID carerId;
    
    @NotBlank(message = "bookedBy is required")
    @Size(max = 255, message = "bookedBy must be at most 255 characters")
    private String bookedBy;
    
    /**
     * Optional legacy field kept for backwards compatibility; ignored during orchestration
     * in favor of the authoritative shift start time loaded from booking-service.
     */
    private LocalDateTime startTime;
    
    /**
     * Optional legacy field kept for backwards compatibility; ignored during orchestration
     * in favor of the authoritative shift end time loaded from booking-service.
     */
    private LocalDateTime endTime;
    
    public AssignCarerRequest() {}

    public AssignCarerRequest(UUID bookingId, UUID carerId, String bookedBy) {
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.bookedBy = bookedBy;
    }
    
    public AssignCarerRequest(UUID bookingId, UUID carerId, String bookedBy, 
                             LocalDateTime startTime, LocalDateTime endTime) {
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.bookedBy = bookedBy;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    @AssertTrue(message = "endTime must be after startTime")
    public boolean isTimeRangeValid() {
        if (startTime == null || endTime == null) {
            return true;
        }
        return endTime.isAfter(startTime);
    }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public String getBookedBy() { return bookedBy; }
    public void setBookedBy(String bookedBy) { this.bookedBy = bookedBy; }

    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }

    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
}
