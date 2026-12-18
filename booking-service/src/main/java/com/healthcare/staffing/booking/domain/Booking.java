package com.healthcare.staffing.booking.domain;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "bookings")
public class Booking {
    
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;
    
    @NotNull
    @Column(name = "facility_id", nullable = false)
    private UUID facilityId;
    
    @NotNull
    @Column(name = "shift_type", nullable = false)
    private String shift;
    
    @NotNull
    @Column(name = "start_time", nullable = false)
    private LocalDateTime startTime;
    
    @NotNull
    @Column(name = "end_time", nullable = false) 
    private LocalDateTime endTime;
    
    @NotNull
    @Column(name = "grade", nullable = false)
    private String grade;
    
    @NotNull
    @Column(name = "hourly_rate", nullable = false, precision = 38, scale = 2)
    private BigDecimal hourlyRate;
    
    @NotNull
    @Column(name = "location", nullable = false)
    private String location;
    
    @Column(name = "special_requirements")
    private String specialRequirements;
    
    @ElementCollection
    @CollectionTable(name = "booking_qualifications", joinColumns = @JoinColumn(name = "booking_id", nullable = false))
    @Column(name = "qualification", nullable = false)
    private List<String> requiredQualifications;
    
    @Column(name = "assigned_carer_id")
    private UUID assignedCarerId;

    @Column(name = "assignment_token", length = 128)
    private String assignmentToken;
    
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private BookingStatus status = BookingStatus.OPEN;
    
    @NotNull
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    // Constructors
    public Booking() {
        this.id = UUID.randomUUID();
        this.createdAt = LocalDateTime.now();
    }

    public Booking(UUID facilityId, String shift, LocalDateTime startTime, LocalDateTime endTime,
                  String grade, BigDecimal hourlyRate, String location, String specialRequirements,
                  List<String> requiredQualifications) {
        this();
        this.facilityId = facilityId;
        this.shift = shift;
        this.startTime = startTime;
        this.endTime = endTime;
        this.grade = grade;
        this.hourlyRate = hourlyRate;
        this.location = location;
        this.specialRequirements = specialRequirements;
        this.requiredQualifications = requiredQualifications;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    // Getters and Setters
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getFacilityId() { return facilityId; }
    public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

    public String getShift() { return shift; }
    public void setShift(String shift) { this.shift = shift; }

    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }

    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public BigDecimal getHourlyRate() { return hourlyRate; }
    public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

    public List<String> getRequiredQualifications() { return requiredQualifications; }
    public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }

    public UUID getAssignedCarerId() { return assignedCarerId; }
    public void setAssignedCarerId(UUID assignedCarerId) { this.assignedCarerId = assignedCarerId; }

    public String getAssignmentToken() { return assignmentToken; }
    public void setAssignmentToken(String assignmentToken) { this.assignmentToken = assignmentToken; }

    public BookingStatus getStatus() { return status; }
    public void setStatus(BookingStatus status) { this.status = status; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public boolean canEdit() {
        return status == BookingStatus.OPEN;
    }

    public boolean canBook() {
        return status == BookingStatus.OPEN;
    }

    public boolean canPullout() {
        return status == BookingStatus.BOOKED;
    }

    public boolean canCancel() {
        return status == BookingStatus.OPEN || status == BookingStatus.BOOKED;
    }

    public boolean canComplete() {
        return status == BookingStatus.BOOKED;
    }
    
    public enum BookingStatus {
        OPEN, BOOKED, CANCELLED, COMPLETED
    }
}
