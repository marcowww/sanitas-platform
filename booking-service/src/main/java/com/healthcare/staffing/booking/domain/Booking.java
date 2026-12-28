package com.healthcare.staffing.booking.domain;

import com.healthcare.staffing.shared.security.SanitasPrincipal;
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
    @Column(name = "organisation_id", nullable = false)
    private UUID organisationId = SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID;
    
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

    @Column(name = "latitude")
    private Double latitude;

    @Column(name = "longitude")
    private Double longitude;
    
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

    @NotNull
    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy = "SYSTEM:unspecified";

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @Column(name = "booked_by", length = 255)
    private String bookedBy;

    @Column(name = "cancelled_by", length = 255)
    private String cancelledBy;

    @Column(name = "completed_by", length = 255)
    private String completedBy;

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
        this(SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID, facilityId, shift, startTime, endTime,
                grade, hourlyRate, location, specialRequirements, requiredQualifications, "SYSTEM:unspecified");
    }

    public Booking(UUID organisationId, UUID facilityId, String shift, LocalDateTime startTime, LocalDateTime endTime,
                  String grade, BigDecimal hourlyRate, String location, String specialRequirements,
                  List<String> requiredQualifications, String createdBy) {
        this();
        this.organisationId = organisationId;
        this.facilityId = facilityId;
        this.shift = shift;
        this.startTime = startTime;
        this.endTime = endTime;
        this.grade = grade;
        this.hourlyRate = hourlyRate;
        this.location = location;
        this.specialRequirements = specialRequirements;
        this.requiredQualifications = requiredQualifications;
        this.createdBy = createdBy;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    // Getters and Setters
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getOrganisationId() { return organisationId; }
    public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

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

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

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

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }

    public String getBookedBy() { return bookedBy; }
    public void setBookedBy(String bookedBy) { this.bookedBy = bookedBy; }

    public String getCancelledBy() { return cancelledBy; }
    public void setCancelledBy(String cancelledBy) { this.cancelledBy = cancelledBy; }

    public String getCompletedBy() { return completedBy; }
    public void setCompletedBy(String completedBy) { this.completedBy = completedBy; }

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
