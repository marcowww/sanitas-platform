package com.healthcare.staffing.booking.dto;

import com.healthcare.staffing.booking.domain.ShiftSettings;

import java.time.Instant;
import java.util.UUID;

/**
 * @param facilityId empty for the organisation's defaults
 * @param version    send it back when saving; empty when nothing was saved at this level yet
 * @param own        what is set at this level; an empty value is inherited
 * @param inherited  what applies where nothing is set at this level
 * @param effective  what applies now
 */
public record ShiftSettingsResponse(
        UUID organisationId,
        UUID facilityId,
        Long version,
        Own own,
        EffectiveShiftSettings inherited,
        EffectiveShiftSettings effective,
        Instant updatedAt,
        String updatedBy
) {
    public record Own(
            ShiftSettings.Way way,
            Integer holdMinutes,
            Integer shortNoticeHoldMinutes,
            Integer applicationMinutes,
            Integer latestMinutesBeforeStart,
            Integer maxApplicantsPerShift,
            Integer maxWaitingPerCarer
    ) {
    }

    /** @param level the saved row, or null when nothing was saved at this level yet */
    public static ShiftSettingsResponse of(
            UUID organisationId, UUID facilityId, ShiftSettings level, EffectiveShiftSettings inherited) {
        if (level == null) {
            return new ShiftSettingsResponse(organisationId, facilityId, null,
                    new Own(null, null, null, null, null, null, null), inherited, inherited, null, null);
        }
        return new ShiftSettingsResponse(organisationId, facilityId, level.getVersion(),
                new Own(level.getWay(), level.getHoldMinutes(), level.getShortNoticeHoldMinutes(),
                        level.getApplicationMinutes(), level.getLatestMinutesBeforeStart(),
                        level.getMaxApplicantsPerShift(), level.getMaxWaitingPerCarer()),
                inherited, inherited.with(level), level.getUpdatedAt(), level.getUpdatedBy());
    }
}
