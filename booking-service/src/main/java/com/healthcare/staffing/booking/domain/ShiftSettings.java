package com.healthcare.staffing.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * How carers take shifts: one row with an organisation's defaults and one per care home. An empty
 * value is inherited. Kept here until organisation-service exists (A-15).
 */
@Entity
@Table(name = "shift_settings")
@IdClass(ShiftSettings.Key.class)
public class ShiftSettings {

    public enum Way { HOLD, APPLY, OFF }

    public static class Key implements Serializable {
        private UUID organisationId;
        private UUID scopeId;

        public Key() {
        }

        public Key(UUID organisationId, UUID scopeId) {
            this.organisationId = organisationId;
            this.scopeId = scopeId;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key
                    && Objects.equals(organisationId, key.organisationId)
                    && Objects.equals(scopeId, key.scopeId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(organisationId, scopeId);
        }
    }

    @Id
    @Column(name = "organisation_id", nullable = false)
    private UUID organisationId;

    /** The care home's ID, or the organisation's own ID for its defaults. */
    @Id
    @Column(name = "scope_id", nullable = false)
    private UUID scopeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "way", length = 16)
    private Way way;

    @Column(name = "hold_minutes")
    private Integer holdMinutes;

    @Column(name = "short_notice_hold_minutes")
    private Integer shortNoticeHoldMinutes;

    @Column(name = "application_minutes")
    private Integer applicationMinutes;

    @Column(name = "latest_minutes_before_start")
    private Integer latestMinutesBeforeStart;

    @Column(name = "max_applicants_per_shift")
    private Integer maxApplicantsPerShift;

    @Column(name = "max_waiting_per_carer")
    private Integer maxWaitingPerCarer;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected ShiftSettings() {
    }

    public ShiftSettings(UUID organisationId, UUID scopeId) {
        this.organisationId = organisationId;
        this.scopeId = scopeId;
    }

    /** Replaces every value. An empty one is inherited from then on. */
    public void replace(Way way, Integer holdMinutes, Integer shortNoticeHoldMinutes, Integer applicationMinutes,
                        Integer latestMinutesBeforeStart, Integer maxApplicantsPerShift, Integer maxWaitingPerCarer,
                        String actor, Instant now) {
        this.way = way;
        this.holdMinutes = holdMinutes;
        this.shortNoticeHoldMinutes = shortNoticeHoldMinutes;
        this.applicationMinutes = applicationMinutes;
        this.latestMinutesBeforeStart = latestMinutesBeforeStart;
        this.maxApplicantsPerShift = maxApplicantsPerShift;
        this.maxWaitingPerCarer = maxWaitingPerCarer;
        this.updatedBy = actor;
        this.updatedAt = now;
    }

    public UUID getOrganisationId() { return organisationId; }
    public UUID getScopeId() { return scopeId; }
    public Way getWay() { return way; }
    public Integer getHoldMinutes() { return holdMinutes; }
    public Integer getShortNoticeHoldMinutes() { return shortNoticeHoldMinutes; }
    public Integer getApplicationMinutes() { return applicationMinutes; }
    public Integer getLatestMinutesBeforeStart() { return latestMinutesBeforeStart; }
    public Integer getMaxApplicantsPerShift() { return maxApplicantsPerShift; }
    public Integer getMaxWaitingPerCarer() { return maxWaitingPerCarer; }
    public String getUpdatedBy() { return updatedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
