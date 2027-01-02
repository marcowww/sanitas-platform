package com.healthcare.staffing.orchestration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * Mirrors {@code booking-service}'s {@code ShiftRequestTicket} returned by internal shift-request
 * step endpoints and {@code GET /api/shift-requests/unfinished} (#80).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShiftRequestTicketSummary(
        UUID id,
        UUID bookingId,
        UUID carerId,
        String way,
        String state,
        String timeState,
        int attempt,
        String assignmentToken,
        Instant deadline,
        Instant startTime,
        Instant endTime,
        Instant releaseNotBefore,
        boolean blockMayStillArrive
) {
    public boolean isHold() {
        return "HOLD".equals(way);
    }

    public boolean isApply() {
        return "APPLY".equals(way);
    }

    public boolean isWaiting() {
        return "WAITING".equals(state);
    }

    public boolean isChosen() {
        return "CHOSEN".equals(state);
    }

    public boolean isAccepted() {
        return "ACCEPTED".equals(state);
    }

    public boolean isReserving() {
        return "RESERVING".equals(timeState);
    }

    public boolean isReserved() {
        return "RESERVED".equals(timeState);
    }

    public boolean isReleasing() {
        return "RELEASING".equals(timeState);
    }
}
