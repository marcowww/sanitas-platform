package com.healthcare.staffing.shared.events.booking;

import java.math.BigDecimal;

/**
 * Shared pure-Java policy defining which shift edits count as a material change of terms across
 * invitations and shift requests (PF-15 / PF-46 / #80).
 *
 * <p>Changing time, location/coordinates, grade, required qualifications, shift type, or lowering
 * {@code hourlyRate} below the baseline is material. Raising pay or editing {@code specialRequirements}
 * notes alone is non-material.</p>
 */
public final class ShiftTermsPolicy {

    private ShiftTermsPolicy() {
    }

    /**
     * Returns {@code true} when {@code changes} modifies a non-rate field that always invalidates
     * pending invitations and waiting shift requests.
     */
    public static boolean isAlwaysMaterialChange(BookingChanges changes) {
        if (changes == null) {
            return false;
        }
        return changes.getStartTime() != null
                || changes.getEndTime() != null
                || changes.getLocation() != null
                || changes.getLatitude() != null
                || changes.getLongitude() != null
                || changes.getGrade() != null
                || changes.getRequiredQualifications() != null
                || changes.getShift() != null;
    }

    /**
     * Returns {@code true} when {@code changes} lowers {@code hourlyRate} strictly below
     * {@code baselineHourlyRate}.
     */
    public static boolean isRateLowered(BookingChanges changes, BigDecimal baselineHourlyRate) {
        return changes != null
                && changes.getHourlyRate() != null
                && baselineHourlyRate != null
                && changes.getHourlyRate().compareTo(baselineHourlyRate) < 0;
    }

    /**
     * Returns {@code true} when {@code changes} materially alters shift terms relative to
     * {@code baselineHourlyRate}.
     */
    public static boolean isMaterialChange(BookingChanges changes, BigDecimal baselineHourlyRate) {
        return isAlwaysMaterialChange(changes) || isRateLowered(changes, baselineHourlyRate);
    }
}
