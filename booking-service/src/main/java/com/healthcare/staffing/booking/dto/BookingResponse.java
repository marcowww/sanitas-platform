package com.healthcare.staffing.booking.dto;

import com.healthcare.staffing.booking.domain.Booking;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record BookingResponse(
        UUID id,
        UUID facilityId,
        String shift,
        LocalDateTime startTime,
        LocalDateTime endTime,
        String grade,
        BigDecimal hourlyRate,
        String location,
        String specialRequirements,
        List<String> requiredQualifications,
        UUID assignedCarerId,
        Booking.BookingStatus status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public BookingResponse {
        requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
    }

    public static BookingResponse from(Booking booking) {
        return new BookingResponse(
                booking.getId(),
                booking.getFacilityId(),
                booking.getShift(),
                booking.getStartTime(),
                booking.getEndTime(),
                booking.getGrade(),
                booking.getHourlyRate(),
                booking.getLocation(),
                booking.getSpecialRequirements(),
                booking.getRequiredQualifications(),
                booking.getAssignedCarerId(),
                booking.getStatus(),
                booking.getCreatedAt(),
                booking.getUpdatedAt()
        );
    }
}
