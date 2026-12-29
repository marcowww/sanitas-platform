package com.healthcare.staffing.orchestration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BookingSummary(
        UUID id,
        Instant startTime,
        Instant endTime,
        String status,
        UUID assignedCarerId
) {
}
