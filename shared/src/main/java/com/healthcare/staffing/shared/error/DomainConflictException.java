package com.healthcare.staffing.shared.error;

/**
 * Thrown when a command conflicts with the current authoritative domain state
 * (for example, booking an already-booked shift or overlapping availability blocks) (HTTP 409).
 */
public class DomainConflictException extends RuntimeException {

    public DomainConflictException(String message) {
        super(message);
    }

    public DomainConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
