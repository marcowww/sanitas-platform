package com.healthcare.staffing.shared.error;

/**
 * Thrown when command input fails domain validation rules (HTTP 400).
 * Extends {@link IllegalArgumentException} to remain compatible with callers
 * catching standard argument validation exceptions.
 */
public class DomainValidationException extends IllegalArgumentException {

    public DomainValidationException(String message) {
        super(message);
    }

    public DomainValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
