package com.healthcare.staffing.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A carer's request to take a shift (#80). Only change one while its shift's row is locked, see
 * {@link com.healthcare.staffing.booking.service.ShiftGate}.
 *
 * <p>The carer's time is blocked in carer-service. {@link TimeState} is the lasting record of that
 * block, so that an interrupted request can be repaired.</p>
 */
@Entity
@Table(name = "shift_requests")
public class ShiftRequest {

    /** A block that is still on its way can arrive this long after the last attempt to make it. */
    public static final Duration BLOCK_MAY_ARRIVE = Duration.ofSeconds(60);
    /** Leaves the orchestrator time to release a block itself before the repair job does. */
    public static final Duration RELEASE_PAUSE = Duration.ofSeconds(10);

    public enum Way { HOLD, APPLY }

    public enum State {
        WAITING, CHOSEN, ACCEPTED, DECLINED, WITHDRAWN, EXPIRED, CLOSED;

        public boolean isActive() {
            return this == WAITING || this == CHOSEN;
        }
    }

    public enum TimeState { NONE, RESERVING, RESERVED, RELEASING, RELEASED }

    public enum CloseReason {
        OTHER_CARER_CHOSEN, TERMS_CHANGED, SHIFT_CANCELLED, NOT_ELIGIBLE, NOT_AVAILABLE, INTERRUPTED
    }

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;

    @Column(name = "organisation_id", nullable = false)
    private UUID organisationId;

    @Column(name = "facility_id", nullable = false)
    private UUID facilityId;

    @Column(name = "carer_id", nullable = false)
    private UUID carerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "way", nullable = false, length = 16)
    private Way way;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private State state;

    @Column(name = "deadline", nullable = false)
    private Instant deadline;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "terms_version", nullable = false)
    private long termsVersion;

    @Column(name = "shift_type", nullable = false)
    private String shift;

    @Column(name = "start_time", nullable = false)
    private Instant startTime;

    @Column(name = "end_time", nullable = false)
    private Instant endTime;

    @Column(name = "grade", nullable = false)
    private String grade;

    @Column(name = "hourly_rate", nullable = false, precision = 38, scale = 2)
    private BigDecimal hourlyRate;

    @Column(name = "location", nullable = false)
    private String location;

    @Enumerated(EnumType.STRING)
    @Column(name = "time_state", nullable = false, length = 16)
    private TimeState timeState = TimeState.NONE;

    @Column(name = "attempt", nullable = false)
    private int attempt;

    /** Set while a block may still be on its way, also after the request has ended. */
    @Column(name = "reserving_since")
    private Instant reservingSince;

    @Column(name = "release_not_before")
    private Instant releaseNotBefore;

    @Column(name = "ended_terms_version")
    private Long endedTermsVersion;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "ended_by")
    private String endedBy;

    @Column(name = "decline_reason", length = 500)
    private String declineReason;

    @Column(name = "declined_to_invite", nullable = false)
    private boolean declinedToInvite;

    @Enumerated(EnumType.STRING)
    @Column(name = "close_reason", length = 32)
    private CloseReason closeReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected ShiftRequest() {
    }

    public ShiftRequest(Booking booking, UUID carerId, Way way, Instant deadline, String idempotencyKey, Instant now) {
        this.id = UUID.randomUUID();
        this.bookingId = booking.getId();
        this.organisationId = booking.getOrganisationId();
        this.facilityId = booking.getFacilityId();
        this.carerId = carerId;
        this.way = way;
        this.state = State.WAITING;
        this.deadline = deadline;
        this.idempotencyKey = idempotencyKey;
        this.termsVersion = booking.getTermsVersion();
        this.shift = booking.getShift();
        this.startTime = booking.getStartTime();
        this.endTime = booking.getEndTime();
        this.grade = booking.getGrade();
        this.hourlyRate = booking.getHourlyRate();
        this.location = booking.getLocation();
        this.createdAt = now;
        if (way == Way.HOLD) {
            startReserving(now);
        }
    }

    /** True for the one request that keeps the shift {@code HELD}. */
    public boolean holdsShift() {
        return state == State.CHOSEN || (state == State.WAITING && way == Way.HOLD);
    }

    public boolean isOverdue(Instant now) {
        return state == State.WAITING && !deadline.isAfter(now);
    }

    /** Names this attempt's time block in carer-service, and the booking that follows from it. */
    public String assignmentToken() {
        return attempt == 0 ? null : "shift-request:" + id + ":" + attempt;
    }

    public void choose(Instant now) {
        state = State.CHOSEN;
        startReserving(now);
    }

    private void startReserving(Instant now) {
        attempt++;
        timeState = TimeState.RESERVING;
        reservingSince = now;
        releaseNotBefore = null;
    }

    /** Call before every new try to make the block, so that a repair waits for that one too. */
    public void reserveAgain(Instant now) {
        reservingSince = now;
    }

    public void timeReserved() {
        timeState = TimeState.RESERVED;
        reservingSince = null;
    }

    public void timeReleased() {
        timeState = TimeState.RELEASED;
        reservingSince = null;
        releaseNotBefore = null;
    }

    /** True once the block can be released without one arriving afterwards. */
    public boolean canReleaseTime(Instant now) {
        return reservingSince == null || !releaseNotBefore.isAfter(now);
    }

    public boolean isStuckReserving(Instant now) {
        return timeState == TimeState.RESERVING && !reservingSince.plus(BLOCK_MAY_ARRIVE).isAfter(now);
    }

    public void accept(long currentTermsVersion, String actor, Instant now) {
        end(State.ACCEPTED, currentTermsVersion, actor, now);
        timeReserved();
    }

    public void decline(String reason, boolean toInvite, long currentTermsVersion, String actor, Instant now) {
        end(State.DECLINED, currentTermsVersion, actor, now);
        letGoOfTime(now);
        declineReason = reason;
        declinedToInvite = toInvite;
    }

    public void withdraw(long currentTermsVersion, String actor, Instant now) {
        end(State.WITHDRAWN, currentTermsVersion, actor, now);
        letGoOfTime(now);
    }

    public void expire(long currentTermsVersion, String actor, Instant now) {
        end(State.EXPIRED, currentTermsVersion, actor, now);
        letGoOfTime(now);
    }

    public void close(CloseReason reason, long currentTermsVersion, String actor, Instant now) {
        end(State.CLOSED, currentTermsVersion, actor, now);
        letGoOfTime(now);
        closeReason = reason;
    }

    /** Undoes an interrupted choice: the manager can choose this carer again once the time is released. */
    public void waitAgain(Instant now) {
        state = State.WAITING;
        letGoOfTime(now);
    }

    private void end(State endState, long currentTermsVersion, String actor, Instant now) {
        state = endState;
        endedTermsVersion = currentTermsVersion;
        endedBy = actor;
        endedAt = now;
    }

    private void letGoOfTime(Instant now) {
        if (timeState == TimeState.RESERVING) {
            timeState = TimeState.RELEASING;
            releaseNotBefore = reservingSince.plus(BLOCK_MAY_ARRIVE);
        } else if (timeState == TimeState.RESERVED) {
            timeState = TimeState.RELEASING;
            releaseNotBefore = now.plus(RELEASE_PAUSE);
        }
    }

    public UUID getId() { return id; }
    public UUID getBookingId() { return bookingId; }
    public UUID getOrganisationId() { return organisationId; }
    public UUID getFacilityId() { return facilityId; }
    public UUID getCarerId() { return carerId; }
    public Way getWay() { return way; }
    public State getState() { return state; }
    public Instant getDeadline() { return deadline; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public long getTermsVersion() { return termsVersion; }
    public String getShift() { return shift; }
    public Instant getStartTime() { return startTime; }
    public Instant getEndTime() { return endTime; }
    public String getGrade() { return grade; }
    public BigDecimal getHourlyRate() { return hourlyRate; }
    public String getLocation() { return location; }
    public TimeState getTimeState() { return timeState; }
    public int getAttempt() { return attempt; }
    public Instant getReservingSince() { return reservingSince; }
    public Instant getReleaseNotBefore() { return releaseNotBefore; }
    public Long getEndedTermsVersion() { return endedTermsVersion; }
    public Instant getEndedAt() { return endedAt; }
    public String getEndedBy() { return endedBy; }
    public String getDeclineReason() { return declineReason; }
    public boolean isDeclinedToInvite() { return declinedToInvite; }
    public CloseReason getCloseReason() { return closeReason; }
    public Instant getCreatedAt() { return createdAt; }
    public Long getVersion() { return version; }
}
