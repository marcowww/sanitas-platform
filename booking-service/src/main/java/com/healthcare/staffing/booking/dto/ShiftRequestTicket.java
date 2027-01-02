package com.healthcare.staffing.booking.dto;

import com.healthcare.staffing.booking.domain.ShiftRequest;

import java.time.Instant;
import java.util.UUID;

/**
 * What the orchestrator needs to carry on with a request.
 *
 * @param assignmentToken  the {@code X-Assignment-Token} of this attempt's time block; empty when no
 *                         time was ever reserved
 * @param releaseNotBefore earliest moment to release the block when {@code timeState} is RELEASING and
 *                         {@code blockMayStillArrive} is true
 */
public record ShiftRequestTicket(
        UUID id,
        UUID bookingId,
        UUID carerId,
        ShiftRequest.Way way,
        ShiftRequest.State state,
        ShiftRequest.TimeState timeState,
        int attempt,
        String assignmentToken,
        Instant deadline,
        Instant startTime,
        Instant endTime,
        Instant releaseNotBefore,
        boolean blockMayStillArrive
) {
    public static ShiftRequestTicket from(ShiftRequest request) {
        return new ShiftRequestTicket(
                request.getId(),
                request.getBookingId(),
                request.getCarerId(),
                request.getWay(),
                request.getState(),
                request.getTimeState(),
                request.getAttempt(),
                request.assignmentToken(),
                request.getDeadline(),
                request.getStartTime(),
                request.getEndTime(),
                request.getReleaseNotBefore(),
                request.getReservingSince() != null);
    }
}
