package com.healthcare.staffing.shared.events.carer;

/**
 * Privacy-minimised work authorization tier derived from {@code Carer.visaStatus} in {@code carer-service}
 * so Kafka events and Redis projections never replicate raw immigration/visa strings (PF-35 / #61, RM-15 / #53).
 */
public enum WorkAuthorization {
    /** Unrestricted right to work (e.g., citizen, settled, permanent resident). */
    UNRESTRICTED,
    /** Restricted right to work subject to facility or visa-condition rules (e.g., work visa). */
    RESTRICTED,
    /** Missing, unknown, or non-authorised status — fails closed in eligibility matching. */
    NONE;

    public static WorkAuthorization fromVisaStatus(String visaStatus) {
        if (visaStatus == null || visaStatus.isBlank()) {
            return NONE;
        }
        return switch (visaStatus.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "BRITISH_CITIZEN", "CITIZEN", "PERMANENT_RESIDENT", "SETTLED" -> UNRESTRICTED;
            case "WORK_VISA" -> RESTRICTED;
            // VISA_REQUIRED ("work visa needed") and any unknown status fail closed
            default -> NONE;
        };
    }
}
