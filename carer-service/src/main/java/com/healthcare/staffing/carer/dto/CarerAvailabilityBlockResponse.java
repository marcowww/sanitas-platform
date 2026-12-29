package com.healthcare.staffing.carer.dto;

import com.healthcare.staffing.carer.domain.CarerAvailabilityBlock;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

public record CarerAvailabilityBlockResponse(
        UUID id,
        UUID carerId,
        UUID bookingId,
        Instant startTime,
        Instant endTime,
        String blockedBy,
        LocalDateTime createdAt
) {
    public static CarerAvailabilityBlockResponse from(CarerAvailabilityBlock block) {
        return new CarerAvailabilityBlockResponse(
                block.getId(),
                block.getCarerId(),
                block.getBookingId(),
                block.getStartTime(),
                block.getEndTime(),
                block.getBlockedBy(),
                block.getCreatedAt()
        );
    }
}
