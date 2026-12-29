package com.healthcare.staffing.orchestration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CarerSummary(
        UUID id,
        UUID organisationId,
        String grade,
        List<String> qualifications,
        String location,
        Double latitude,
        Double longitude,
        String visaStatus,
        Integer maxTravelDistance,
        String status
) {
    public CarerSummary {
        qualifications = qualifications == null ? List.of() : List.copyOf(qualifications);
    }
}
