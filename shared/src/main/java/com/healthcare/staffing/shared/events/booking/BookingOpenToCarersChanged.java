package com.healthcare.staffing.shared.events.booking;

import java.util.UUID;

/**
 * Versioned v1 event signalling whether an {@code OPEN} shift is currently open for carers to see
 * and take (false while held or while an invitation lock is active, true otherwise; PF-46 / #80).
 *
 * <p>Carries no carer identifier, reason, or free text so advisory projections can update carer
 * visibility without leaking private decision details.</p>
 */
public class BookingOpenToCarersChanged extends BookingEvent {

    private boolean openToCarers;

    // Default constructor for Jackson (leaves schemaVersion=0 so unversioned payloads fail closed)
    public BookingOpenToCarersChanged() {
        super();
    }

    public BookingOpenToCarersChanged(
            UUID bookingId, boolean openToCarers, long aggregateVersion, String actorId) {
        super(bookingId, aggregateVersion, actorId);
        this.openToCarers = openToCarers;
    }

    public boolean isOpenToCarers() {
        return openToCarers;
    }

    public void setOpenToCarers(boolean openToCarers) {
        this.openToCarers = openToCarers;
    }
}
