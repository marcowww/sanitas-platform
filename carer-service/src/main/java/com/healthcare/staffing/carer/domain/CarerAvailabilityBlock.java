package com.healthcare.staffing.carer.domain;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "carer_availability_blocks")
public class CarerAvailabilityBlock {
    
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(name = "id", nullable = false)
    private UUID id;
    
    @NotNull
    @Column(name = "carer_id", nullable = false)
    private UUID carerId;
    
    @NotNull
    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;
    
    @NotNull
    @Column(name = "start_time", nullable = false)
    private Instant startTime;
    
    @NotNull
    @Column(name = "end_time", nullable = false)
    private Instant endTime;
    
    @NotNull
    @Column(name = "blocked_by", nullable = false)
    private String blockedBy;

    /** The reservation that created this block, or {@code null} if the caller sent no token. */
    @Column(name = "block_token", length = 128)
    private String blockToken;
    
    @NotNull
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    // Constructors
    public CarerAvailabilityBlock() {}

    public CarerAvailabilityBlock(UUID carerId, UUID bookingId, Instant startTime, 
                                 Instant endTime, String blockedBy) {
        this(carerId, bookingId, startTime, endTime, blockedBy, null);
    }

    public CarerAvailabilityBlock(UUID carerId, UUID bookingId, Instant startTime,
                                 Instant endTime, String blockedBy, String blockToken) {
        this.carerId = carerId;
        this.bookingId = bookingId;
        this.startTime = startTime;
        this.endTime = endTime;
        this.blockedBy = blockedBy;
        this.blockToken = blockToken;
        this.createdAt = LocalDateTime.now();
    }

    // Getters and Setters
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getCarerId() { return carerId; }
    public void setCarerId(UUID carerId) { this.carerId = carerId; }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }

    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }

    public String getBlockedBy() { return blockedBy; }
    public void setBlockedBy(String blockedBy) { this.blockedBy = blockedBy; }

    public String getBlockToken() { return blockToken; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
