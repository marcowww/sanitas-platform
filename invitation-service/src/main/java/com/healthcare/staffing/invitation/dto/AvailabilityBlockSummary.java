package com.healthcare.staffing.invitation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AvailabilityBlockSummary(
        UUID id,
        UUID carerId,
        UUID bookingId,
        Instant startTime,
        Instant endTime
) {
}
