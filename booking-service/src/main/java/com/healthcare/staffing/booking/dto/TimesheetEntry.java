package com.healthcare.staffing.booking.dto;

import java.time.Instant;

/**
 * Worked-hours values supplied by a caller. Every field is optional here; which ones are required
 * depends on the operation and on what was submitted before.
 */
public record TimesheetEntry(
        Instant actualStartTime,
        Instant actualEndTime,
        Integer breakMinutes,
        String notes
) {
    public static TimesheetEntry empty() {
        return new TimesheetEntry(null, null, null, null);
    }

    /** Keeps free-text notes, which may contain personal data, out of logs. */
    @Override
    public String toString() {
        return "TimesheetEntry[actualStartTime=" + actualStartTime + ", actualEndTime=" + actualEndTime
                + ", breakMinutes=" + breakMinutes + ", notes=" + (notes == null ? "null" : "<redacted>") + "]";
    }
}
