package com.healthcare.staffing.shared.error;

/**
 * Thrown when a downstream service call or cross-service orchestration step fails.
 * Preserves the originating HTTP status classification and whether the resulting
 * cross-service state is unknown (for example, when rollback compensation failed).
 */
public class DownstreamServiceException extends RuntimeException {

    private final int statusCode;
    private final boolean unknownOutcome;

    public DownstreamServiceException(String message, int statusCode, Throwable cause) {
        this(message, statusCode, false, cause);
    }

    public DownstreamServiceException(String message, int statusCode, boolean unknownOutcome, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.unknownOutcome = unknownOutcome;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public boolean isUnknownOutcome() {
        return unknownOutcome;
    }
}
