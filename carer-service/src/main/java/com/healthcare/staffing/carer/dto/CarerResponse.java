package com.healthcare.staffing.carer.dto;

import com.healthcare.staffing.carer.domain.Carer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record CarerResponse(
        UUID id,
        UUID organisationId,
        String firstName,
        String lastName,
        String email,
        String phone,
        String location,
        Double latitude,
        Double longitude,
        String grade,
        List<String> qualifications,
        String visaStatus,
        Integer maxTravelDistance,
        Carer.CarerStatus status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String createdBy,
        String updatedBy
) {
    public CarerResponse {
        qualifications = qualifications == null ? List.of() : List.copyOf(qualifications);
    }

    public static CarerResponse from(Carer carer) {
        return new CarerResponse(
                carer.getId(),
                carer.getOrganisationId(),
                carer.getFirstName(),
                carer.getLastName(),
                carer.getEmail(),
                carer.getPhone(),
                carer.getLocation(),
                carer.getLatitude(),
                carer.getLongitude(),
                carer.getGrade(),
                carer.getQualifications(),
                carer.getVisaStatus(),
                carer.getMaxTravelDistance(),
                carer.getStatus(),
                carer.getCreatedAt(),
                carer.getUpdatedAt(),
                carer.getCreatedBy(),
                carer.getUpdatedBy()
        );
    }
}
