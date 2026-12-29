package com.healthcare.staffing.orchestration.dto;

import com.healthcare.staffing.shared.util.StrictInstantDeserializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.UUID;

public class AssignCarerRequest {
    
    @NotNull(message = "bookingId is required")
    private UUID bookingId;
    
    @NotNull(message = "carerId is required")
    private UUID carerId;
    
    /**
     * Optional legacy field kept for backwards compatibility; ignored in favor of the
     * authenticated JWT principal ({@code sub}) (PF-34 / #26).
     */
    @Size(max = 255, message = "bookedBy must be at most 255 characters")
    private String bookedBy;
    
    /**
     * Optional legacy field kept for backwards compatibility; ignored during orchestration
     * in favor of the authoritative shift start time loaded from booking-service.
     */
    @JsonDeserialize(using = StrictInstantDeserializer.class)
    private Instant startTime;
    
    /**
     * Optional legacy field kept for backwards compatibility; ignored during orchestration
     * in favor of the authoritative shift end time loaded from booking-service.
     */
    @JsonDeserialize(using = StrictInstantDeserializer.class)
    private Instant endTime;
    
    public AssignCarerRequest() {}

    public AssignCarerRequest(UUID bookingId, UUID carerId, String bookedBy) {
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.bookedBy = bookedBy;
    }
    
    public AssignCarerRequest(UUID bookingId, UUID carerId, String bookedBy, 
                             Instant startTime, Instant endTime) {
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.bookedBy = bookedBy;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public String getBookedBy() { return bookedBy; }
    public void setBookedBy(String bookedBy) { this.bookedBy = bookedBy; }

    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }

    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }
}
