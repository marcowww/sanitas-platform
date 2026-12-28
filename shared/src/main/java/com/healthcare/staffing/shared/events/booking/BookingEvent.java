package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Versioned v1 envelope for all booking domain events (RM-21 / #29).
 * Carries {@code schemaVersion}, {@code eventId}, UTC {@code occurredAt}, {@code aggregateVersion},
 * and authenticated {@code actorId}; omits redundant {@code eventType} (carried by Kafka type headers).
 */
public abstract class BookingEvent {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private int schemaVersion;

    @NotNull
    private UUID bookingId;

    @NotNull
    private String eventId;

    @NotNull
    private Instant occurredAt;

    private long aggregateVersion;

    private String actorId;

    // Default constructor for Jackson (leaves schemaVersion=0 so unversioned payloads fail closed)
    protected BookingEvent() {
    }

    protected BookingEvent(UUID bookingId, long aggregateVersion, String actorId) {
        this.schemaVersion = CURRENT_SCHEMA_VERSION;
        this.bookingId = bookingId;
        this.eventId = UUID.randomUUID().toString();
        this.occurredAt = Instant.now();
        this.aggregateVersion = aggregateVersion;
        this.actorId = actorId;
    }

    public int getSchemaVersion() { return schemaVersion; }
    public void setSchemaVersion(int schemaVersion) { this.schemaVersion = schemaVersion; }

    public UUID getBookingId() { return bookingId; }
    public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }

    public long getAggregateVersion() { return aggregateVersion; }
    public void setAggregateVersion(long aggregateVersion) { this.aggregateVersion = aggregateVersion; }

    public String getActorId() { return actorId; }
    public void setActorId(String actorId) { this.actorId = actorId; }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[eventId=" + eventId + ", v" + schemaVersion + "]";
    }
}
