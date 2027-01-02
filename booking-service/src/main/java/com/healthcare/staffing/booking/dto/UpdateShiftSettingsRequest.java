package com.healthcare.staffing.booking.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.util.StrictIntegerDeserializer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Replaces every setting at one level. A value that is left out is inherited, so a mistyped name is
 * refused instead of quietly resetting a setting. The ranges are those of #135.
 */
public class UpdateShiftSettingsRequest {

    /** The version that was read, or empty when nothing was saved at this level yet. */
    private Long version;

    private ShiftSettings.Way way;

    @Min(value = 15, message = "holdMinutes must be between 15 and 2880")
    @Max(value = 2880, message = "holdMinutes must be between 15 and 2880")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer holdMinutes;

    @Min(value = 15, message = "shortNoticeHoldMinutes must be between 15 and 720")
    @Max(value = 720, message = "shortNoticeHoldMinutes must be between 15 and 720")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer shortNoticeHoldMinutes;

    @Min(value = 60, message = "applicationMinutes must be between 60 and 20160")
    @Max(value = 20160, message = "applicationMinutes must be between 60 and 20160")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer applicationMinutes;

    @Min(value = 15, message = "latestMinutesBeforeStart must be between 15 and 2880")
    @Max(value = 2880, message = "latestMinutesBeforeStart must be between 15 and 2880")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer latestMinutesBeforeStart;

    @Min(value = 1, message = "maxApplicantsPerShift must be between 1 and 50")
    @Max(value = 50, message = "maxApplicantsPerShift must be between 1 and 50")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer maxApplicantsPerShift;

    @Min(value = 1, message = "maxWaitingPerCarer must be between 1 and 5")
    @Max(value = 5, message = "maxWaitingPerCarer must be between 1 and 5")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer maxWaitingPerCarer;

    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new DomainValidationException("Request contains an unsupported setting");
    }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public ShiftSettings.Way getWay() { return way; }
    public void setWay(ShiftSettings.Way way) { this.way = way; }

    public Integer getHoldMinutes() { return holdMinutes; }
    public void setHoldMinutes(Integer holdMinutes) { this.holdMinutes = holdMinutes; }

    public Integer getShortNoticeHoldMinutes() { return shortNoticeHoldMinutes; }
    public void setShortNoticeHoldMinutes(Integer minutes) { this.shortNoticeHoldMinutes = minutes; }

    public Integer getApplicationMinutes() { return applicationMinutes; }
    public void setApplicationMinutes(Integer applicationMinutes) { this.applicationMinutes = applicationMinutes; }

    public Integer getLatestMinutesBeforeStart() { return latestMinutesBeforeStart; }
    public void setLatestMinutesBeforeStart(Integer minutes) { this.latestMinutesBeforeStart = minutes; }

    public Integer getMaxApplicantsPerShift() { return maxApplicantsPerShift; }
    public void setMaxApplicantsPerShift(Integer max) { this.maxApplicantsPerShift = max; }

    public Integer getMaxWaitingPerCarer() { return maxWaitingPerCarer; }
    public void setMaxWaitingPerCarer(Integer max) { this.maxWaitingPerCarer = max; }
}
