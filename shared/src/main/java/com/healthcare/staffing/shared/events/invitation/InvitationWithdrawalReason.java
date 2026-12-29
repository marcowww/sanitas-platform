package com.healthcare.staffing.shared.events.invitation;

/**
 * Fixed machine-readable reasons for an {@link InvitationWithdrawn} event so Kafka payloads
 * never replicate free-text personal data.
 */
public enum InvitationWithdrawalReason {
    FACILITY_WITHDRAWN,
    BOOKING_CANCELLED,
    SHIFT_TERMS_MODIFIED
}
