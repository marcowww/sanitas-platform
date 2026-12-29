package com.healthcare.staffing.shared.error;

/**
 * Shared machine-readable {@code reasonCode} values attached to RFC 9457 {@code 409 Conflict}
 * {@link org.springframework.http.ProblemDetail} responses across Phase 2 booking and invitation APIs.
 */
public final class ConflictReasonCodes {

    // Booking / worked-hours conflicts (#57 / PF-29)
    public static final String TIMESHEET_ALREADY_SUBMITTED = "TIMESHEET_ALREADY_SUBMITTED";

    // Shift / invitation lifecycle conflicts (#37-#41 / PF-11..PF-15)
    public static final String SHIFT_NOT_OPEN = "SHIFT_NOT_OPEN";
    public static final String SHIFT_ALREADY_STARTED = "SHIFT_ALREADY_STARTED";
    public static final String CARER_NOT_ELIGIBLE = "CARER_NOT_ELIGIBLE";
    public static final String CARER_UNAVAILABLE_OVERLAP = "CARER_UNAVAILABLE_OVERLAP";
    public static final String DUPLICATE_PENDING_INVITATION = "DUPLICATE_PENDING_INVITATION";
    public static final String SHIFT_INVITATION_LIMIT_REACHED = "SHIFT_INVITATION_LIMIT_REACHED";
    public static final String INVITATION_EXPIRED = "INVITATION_EXPIRED";
    public static final String INVITATION_NOT_PENDING = "INVITATION_NOT_PENDING";

    private ConflictReasonCodes() {
    }
}
