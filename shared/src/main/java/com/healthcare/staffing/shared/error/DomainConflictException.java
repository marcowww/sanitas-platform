package com.healthcare.staffing.shared.error;

/**
 * Thrown when a command conflicts with the current authoritative domain state
 * (for example, booking an already-booked shift or overlapping availability blocks) (HTTP 409).
 */
public class DomainConflictException extends RuntimeException {

    private final String reasonCode;

    public DomainConflictException(String message) {
        this(message, null, null);
    }

    public DomainConflictException(String message, Throwable cause) {
        this(message, null, cause);
    }

    private DomainConflictException(String message, String reasonCode, Throwable cause) {
        super(message, cause);
        this.reasonCode = normalizeReasonCode(reasonCode);
    }

    public static DomainConflictException withReasonCode(String reasonCode, String message) {
        return new DomainConflictException(message, reasonCode, null);
    }

    public static DomainConflictException withReasonCode(String reasonCode, String message, Throwable cause) {
        return new DomainConflictException(message, reasonCode, cause);
    }

    public String getReasonCode() {
        return reasonCode;
    }

    private static String normalizeReasonCode(String reasonCode) {
        if (reasonCode == null) {
            return null;
        }
        String trimmed = reasonCode.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
