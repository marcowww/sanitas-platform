package com.healthcare.staffing.shared.error;

/**
 * Thrown when an authenticated caller lacks resource ownership, tenancy scope,
 * or role permission to perform the requested operation (HTTP 403 Forbidden).
 */
public class DomainForbiddenException extends RuntimeException {

    public DomainForbiddenException(String message) {
        super(message);
    }

    public DomainForbiddenException(String message, Throwable cause) {
        super(message, cause);
    }
}
