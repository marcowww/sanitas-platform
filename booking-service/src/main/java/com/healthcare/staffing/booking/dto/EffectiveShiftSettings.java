package com.healthcare.staffing.booking.dto;

import com.healthcare.staffing.booking.domain.ShiftSettings;

/** The values that apply at a care home, after inheriting what it didn't set itself. */
public record EffectiveShiftSettings(
        ShiftSettings.Way way,
        int holdMinutes,
        int shortNoticeHoldMinutes,
        int applicationMinutes,
        int latestMinutesBeforeStart,
        int maxApplicantsPerShift,
        int maxWaitingPerCarer
) {
    /** The defaults the owner chose (A-01 to A-05, #135). */
    public static final EffectiveShiftSettings DEFAULTS =
            new EffectiveShiftSettings(ShiftSettings.Way.HOLD, 720, 60, 2880, 15, 20, 1);

    /** Applies one level on top of these values. */
    public EffectiveShiftSettings with(ShiftSettings level) {
        return new EffectiveShiftSettings(
                level.getWay() != null ? level.getWay() : way,
                orElse(level.getHoldMinutes(), holdMinutes),
                orElse(level.getShortNoticeHoldMinutes(), shortNoticeHoldMinutes),
                orElse(level.getApplicationMinutes(), applicationMinutes),
                orElse(level.getLatestMinutesBeforeStart(), latestMinutesBeforeStart),
                orElse(level.getMaxApplicantsPerShift(), maxApplicantsPerShift),
                orElse(level.getMaxWaitingPerCarer(), maxWaitingPerCarer));
    }

    private static int orElse(Integer own, int inherited) {
        return own != null ? own : inherited;
    }
}
