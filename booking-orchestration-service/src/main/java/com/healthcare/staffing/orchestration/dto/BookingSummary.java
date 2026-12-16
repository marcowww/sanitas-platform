package com.healthcare.staffing.orchestration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BookingSummary(
        UUID id,
        LocalDateTime startTime,
        LocalDateTime endTime,
        String status,
        UUID assignedCarerId
) {
}
