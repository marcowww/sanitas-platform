package com.healthcare.staffing.invitation.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "invitations")
public class Invitation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "organisation_id", nullable = false, updatable = false)
    private UUID organisationId;

    @Column(name = "facility_id", nullable = false, updatable = false)
    private UUID facilityId;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private UUID bookingId;

    @Column(name = "carer_id", nullable = false, updatable = false)
    private UUID carerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private InvitationStatus status;

    @Column(name = "offered_hourly_rate", nullable = false, precision = 38, scale = 2)
    private BigDecimal offeredHourlyRate;

    @Column(name = "shift_start_time", updatable = false)
    private Instant shiftStartTime;

    @Column(name = "shift_end_time", updatable = false)
    private Instant shiftEndTime;

    @Column(name = "shift_location", length = 255, updatable = false)
    private String shiftLocation;

    @Column(name = "shift_terms_version", updatable = false)
    private Long shiftTermsVersion;

    @Column(name = "lock_synced", nullable = false)
    private boolean lockSynced;

    @Column(name = "lock_release_pending", nullable = false)
    private boolean lockReleasePending;

    @Column(name = "message", length = 1000)
    private String message;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "invitation_soft_exclusion_reasons",
            joinColumns = @JoinColumn(name = "invitation_id"))
    @Column(name = "reason", nullable = false, length = 64)
    private List<String> softExclusionReasons = new ArrayList<>();

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Column(name = "response_reason", length = 500)
    private String responseReason;

    @Column(name = "invited_by", nullable = false, length = 255)
    private String invitedBy;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected Invitation() {
    }

    public Invitation(
            UUID id,
            UUID organisationId,
            UUID facilityId,
            UUID bookingId,
            UUID carerId,
            BigDecimal offeredHourlyRate,
            String message,
            List<String> softExclusionReasons,
            Instant expiresAt,
            String invitedBy,
            Instant createdAt) {
        this(
                id,
                organisationId,
                facilityId,
                bookingId,
                carerId,
                InvitationStatus.PENDING,
                offeredHourlyRate,
                null,
                message,
                softExclusionReasons,
                expiresAt,
                invitedBy,
                createdAt);
    }

    private Invitation(
            UUID id,
            UUID organisationId,
            UUID facilityId,
            UUID bookingId,
            UUID carerId,
            InvitationStatus status,
            BigDecimal offeredHourlyRate,
            Long shiftTermsVersion,
            String message,
            List<String> softExclusionReasons,
            Instant expiresAt,
            String invitedBy,
            Instant createdAt) {
        this.id = id;
        this.organisationId = organisationId;
        this.facilityId = facilityId;
        this.bookingId = bookingId;
        this.carerId = carerId;
        this.status = status;
        this.offeredHourlyRate = offeredHourlyRate;
        this.shiftTermsVersion = shiftTermsVersion;
        this.lockSynced = false;
        this.lockReleasePending = false;
        this.message = message;
        this.softExclusionReasons = softExclusionReasons == null
                ? new ArrayList<>()
                : new ArrayList<>(softExclusionReasons);
        this.expiresAt = expiresAt;
        this.invitedBy = invitedBy;
        this.createdAt = createdAt;
    }

    public static Invitation preparing(
            UUID id,
            UUID organisationId,
            UUID facilityId,
            UUID bookingId,
            UUID carerId,
            BigDecimal offeredHourlyRate,
            long shiftTermsVersion,
            String message,
            List<String> softExclusionReasons,
            Instant expiresAt,
            String invitedBy,
            Instant createdAt) {
        return new Invitation(
                id,
                organisationId,
                facilityId,
                bookingId,
                carerId,
                InvitationStatus.PREPARING,
                offeredHourlyRate,
                shiftTermsVersion,
                message,
                softExclusionReasons,
                expiresAt,
                invitedBy,
                createdAt);
    }

    public UUID getId() { return id; }
    public UUID getOrganisationId() { return organisationId; }
    public UUID getFacilityId() { return facilityId; }
    public UUID getBookingId() { return bookingId; }
    public UUID getCarerId() { return carerId; }
    public InvitationStatus getStatus() { return status; }
    public void setStatus(InvitationStatus status) { this.status = status; }
    public BigDecimal getOfferedHourlyRate() { return offeredHourlyRate; }
    public String getMessage() { return message; }
    public List<String> getSoftExclusionReasons() {
        return softExclusionReasons == null ? List.of() : List.copyOf(softExclusionReasons);
    }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
    public String getResponseReason() { return responseReason; }
    public void setResponseReason(String responseReason) { this.responseReason = responseReason; }
    public String getInvitedBy() { return invitedBy; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Long getVersion() { return version; }

    public long aggregateVersion() {
        return version == null ? 0L : version;
    }

    public boolean isPending() {
        return status == InvitationStatus.PENDING;
    }

    /** Records the shift as offered. Call before the invitation is first saved. */
    public void recordShiftSnapshot(Instant startTime, Instant endTime, String location) {
        this.shiftStartTime = startTime;
        this.shiftEndTime = endTime;
        this.shiftLocation = location;
    }

    public Instant getShiftStartTime() { return shiftStartTime; }
    public Instant getShiftEndTime() { return shiftEndTime; }
    public String getShiftLocation() { return shiftLocation; }
    public Long getShiftTermsVersion() { return shiftTermsVersion; }
    public long effectiveShiftTermsVersion() { return shiftTermsVersion == null ? 0L : shiftTermsVersion; }
    public boolean isLockSynced() { return lockSynced; }
    public void setLockSynced(boolean lockSynced) { this.lockSynced = lockSynced; }
    public boolean isLockReleasePending() { return lockReleasePending; }
    public void setLockReleasePending(boolean lockReleasePending) { this.lockReleasePending = lockReleasePending; }
}
