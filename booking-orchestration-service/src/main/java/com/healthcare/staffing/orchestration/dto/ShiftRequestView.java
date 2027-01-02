package com.healthcare.staffing.orchestration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Mirrors {@code booking-service}'s {@code ShiftRequestResponse} so callers of
 * {@code /api/booking-orchestration/shift-requests/**} receive the same shape as
 * {@code GET /api/shift-requests/**} without exposing internal orchestrator fields (#80).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShiftRequestView(
        UUID id,
        UUID bookingId,
        UUID organisationId,
        UUID facilityId,
        UUID carerId,
        String way,
        String state,
        Instant askedAt,
        Instant deadline,
        boolean beingReserved,
        int attempt,
        Long termsVersion,
        String shift,
        Instant startTime,
        Instant endTime,
        String grade,
        BigDecimal hourlyRate,
        String location,
        Instant endedAt,
        String declineReason,
        String closeReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean declinedToInvite,
        @JsonInclude(JsonInclude.Include.NON_NULL) String endedBy
) {
    /**
     * Minimal fallback built from a committed {@link ShiftRequestTicketSummary} if a trailing
     * read of {@code GET /api/shift-requests/{id}} fails after the write already committed.
     * Only {@code id}, {@code bookingId}, {@code carerId}, {@code way}, {@code state},
     * {@code deadline}, {@code startTime}, {@code endTime}, {@code beingReserved} and
     * {@code attempt} are guaranteed to be populated.
     */
    public static ShiftRequestView fromTicketFallback(ShiftRequestTicketSummary ticket) {
        return new ShiftRequestView(
                ticket.id(),
                ticket.bookingId(),
                null,
                null,
                ticket.carerId(),
                ticket.way(),
                ticket.state(),
                null,
                ticket.deadline(),
                ticket.isReserving(),
                ticket.attempt(),
                null,
                null,
                ticket.startTime(),
                ticket.endTime(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }
}
