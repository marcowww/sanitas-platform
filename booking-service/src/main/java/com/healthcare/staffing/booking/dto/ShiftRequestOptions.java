package com.healthcare.staffing.booking.dto;

import com.healthcare.staffing.booking.domain.ShiftRequest;

import java.time.Instant;
import java.util.UUID;

/**
 * Whether a carer can take a shift right now. Only advice: it is checked again when they ask.
 *
 * @param way          what taking it means: HOLD keeps it for them, APPLY puts them among others
 * @param answerBy     until when the care home could answer if they asked now
 * @param reasonCode   why they can't, as in a {@code 409}; empty when they can, or when they already asked
 * @param ownRequestId their own request that is still waiting on this shift
 */
public record ShiftRequestOptions(
        UUID bookingId,
        boolean canRequest,
        String reasonCode,
        ShiftRequest.Way way,
        Instant answerBy,
        long termsVersion,
        UUID ownRequestId
) {
}
