package com.healthcare.staffing.booking.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.booking.domain.ShiftRequest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A request as its carer and the care home's managers see it, with the shift as it was when the carer
 * asked.
 *
 * @param beingReserved  the carer's time isn't reserved yet: don't tell them the shift is held, and a
 *                       manager can't accept yet
 * @param attempt        send it back when confirming or ending the request
 * @param declinedToInvite managers only: a carer is never told that someone else was invited
 */
public record ShiftRequestResponse(
        UUID id,
        UUID bookingId,
        UUID organisationId,
        UUID facilityId,
        UUID carerId,
        ShiftRequest.Way way,
        ShiftRequest.State state,
        Instant askedAt,
        Instant deadline,
        boolean beingReserved,
        int attempt,
        long termsVersion,
        String shift,
        Instant startTime,
        Instant endTime,
        String grade,
        BigDecimal hourlyRate,
        String location,
        Instant endedAt,
        String declineReason,
        ShiftRequest.CloseReason closeReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean declinedToInvite,
        @JsonInclude(JsonInclude.Include.NON_NULL) String endedBy
) {
    public static ShiftRequestResponse from(ShiftRequest request, boolean forManager, Instant now) {
        boolean overdue = request.isOverdue(now);
        return new ShiftRequestResponse(
                request.getId(),
                request.getBookingId(),
                request.getOrganisationId(),
                request.getFacilityId(),
                request.getCarerId(),
                request.getWay(),
                // The job that ends overdue requests runs a little later
                overdue ? ShiftRequest.State.EXPIRED : request.getState(),
                request.getCreatedAt(),
                request.getDeadline(),
                !overdue && request.getTimeState() == ShiftRequest.TimeState.RESERVING,
                request.getAttempt(),
                request.getTermsVersion(),
                request.getShift(),
                request.getStartTime(),
                request.getEndTime(),
                request.getGrade(),
                request.getHourlyRate(),
                request.getLocation(),
                overdue ? request.getDeadline() : request.getEndedAt(),
                request.getDeclineReason(),
                request.getCloseReason(),
                forManager ? request.isDeclinedToInvite() : null,
                forManager ? request.getEndedBy() : null);
    }
}
