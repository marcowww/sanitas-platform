package com.healthcare.staffing.invitation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BookingSummary(
        UUID id,
        UUID organisationId,
        UUID facilityId,
        Instant startTime,
        Instant endTime,
        String grade,
        BigDecimal hourlyRate,
        String location,
        Double latitude,
        Double longitude,
        List<String> requiredQualifications,
        String status,
        UUID assignedCarerId
) {
    public BookingSummary {
        requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
    }
}
