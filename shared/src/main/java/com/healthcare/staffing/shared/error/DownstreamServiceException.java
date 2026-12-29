package com.healthcare.staffing.shared.error;

/**
 * Thrown when a downstream service call or cross-service orchestration step fails.
 * Preserves the originating HTTP status classification and whether the resulting
 * cross-service state is unknown (for example, when rollback compensation failed).
 */
public class DownstreamServiceException extends RuntimeException {

    private final int statusCode;
    private final boolean unknownOutcome;
    private final String reasonCode;

    public DownstreamServiceException(String message, int statusCode, Throwable cause) {
        this(message, statusCode, false, null, cause);
    }

    public DownstreamServiceException(String message, int statusCode, boolean unknownOutcome, Throwable cause) {
        this(message, statusCode, unknownOutcome, null, cause);
    }

    public DownstreamServiceException(
            String message, int statusCode, boolean unknownOutcome, String reasonCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.unknownOutcome = unknownOutcome;
        this.reasonCode = normalizeReasonCode(reasonCode);
    }

    public int getStatusCode() {
        return statusCode;
    }

    public boolean isUnknownOutcome() {
        return unknownOutcome;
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
