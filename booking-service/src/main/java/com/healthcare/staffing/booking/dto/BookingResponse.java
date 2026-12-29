package com.healthcare.staffing.booking.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.shared.security.SanitasPrincipal;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record BookingResponse(
        UUID id,
        UUID organisationId,
        UUID facilityId,
        String shift,
        Instant startTime,
        Instant endTime,
        String grade,
        BigDecimal hourlyRate,
        String location,
        Double latitude,
        Double longitude,
        String specialRequirements,
        List<String> requiredQualifications,
        UUID assignedCarerId,
        Booking.BookingStatus status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String createdBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String updatedBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String bookedBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String cancelledBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String completedBy
) {
    public BookingResponse {
        requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
    }

    public static BookingResponse from(Booking booking) {
        return new BookingResponse(
                booking.getId(),
                booking.getOrganisationId(),
                booking.getFacilityId(),
                booking.getShift(),
                booking.getStartTime(),
                booking.getEndTime(),
                booking.getGrade(),
                booking.getHourlyRate(),
                booking.getLocation(),
                booking.getLatitude(),
                booking.getLongitude(),
                booking.getSpecialRequirements(),
                booking.getRequiredQualifications(),
                booking.getAssignedCarerId(),
                booking.getStatus(),
                booking.getCreatedAt(),
                booking.getUpdatedAt(),
                booking.getCreatedBy(),
                booking.getUpdatedBy(),
                booking.getBookedBy(),
                booking.getCancelledBy(),
                booking.getCompletedBy()
        );
    }

    /**
     * Builds a caller-appropriate booking response, omitting internal actor identifiers
     * ({@code createdBy}, {@code updatedBy}, {@code bookedBy}, {@code cancelledBy}, {@code completedBy})
     * when the caller is a non-administrative {@code CARER} so other users' JWT subjects are not exposed.
     */
    public static BookingResponse from(Booking booking, SanitasPrincipal principal) {
        if (principal != null
                && !principal.isSystemReconciler()
                && !principal.isOrgAdmin()
                && !principal.isFacilityManager()) {
            return new BookingResponse(
                    booking.getId(),
                    booking.getOrganisationId(),
                    booking.getFacilityId(),
                    booking.getShift(),
                    booking.getStartTime(),
                    booking.getEndTime(),
                    booking.getGrade(),
                    booking.getHourlyRate(),
                    booking.getLocation(),
                    booking.getLatitude(),
                    booking.getLongitude(),
                    booking.getSpecialRequirements(),
                    booking.getRequiredQualifications(),
                    booking.getAssignedCarerId(),
                    booking.getStatus(),
                    booking.getCreatedAt(),
                    booking.getUpdatedAt(),
                    null,
                    null,
                    null,
                    null,
                    null
            );
        }
        return from(booking);
    }
}
