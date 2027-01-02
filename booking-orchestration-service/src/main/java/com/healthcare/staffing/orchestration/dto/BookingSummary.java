package com.healthcare.staffing.orchestration.dto;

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
        UUID assignedCarerId,
        Long termsVersion
) {
    public BookingSummary {
        requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
    }

    public BookingSummary(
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
            UUID assignedCarerId) {
        this(id, organisationId, facilityId, startTime, endTime, grade, hourlyRate,
                location, latitude, longitude, requiredQualifications, status, assignedCarerId, 0L);
    }

    /** Convenience constructor for tests focusing on shift time range and assignment status. */
    public BookingSummary(UUID id, Instant startTime, Instant endTime, String status, UUID assignedCarerId) {
        this(id, null, null, startTime, endTime, null, null, null, null, null, List.of(), status, assignedCarerId, 0L);
    }

    public long effectiveTermsVersion() {
        return termsVersion == null ? 0L : termsVersion;
    }
}
