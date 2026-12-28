package com.healthcare.staffing.shared.events.booking;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class BookingModified extends BookingEvent {
    @NotNull
    private BookingChanges changes;

    @NotNull
    private String modificationReason;

    // Default constructor for Jackson
    public BookingModified() {
        super();
    }

    public BookingModified(UUID bookingId, BookingChanges changes, String modificationReason,
                           long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.changes = changes;
        this.modificationReason = modificationReason;
    }

    public BookingChanges getChanges() { return changes; }
    public void setChanges(BookingChanges changes) { this.changes = changes; }

    public String getModificationReason() { return modificationReason; }
    public void setModificationReason(String modificationReason) { this.modificationReason = modificationReason; }
}
