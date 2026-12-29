package com.healthcare.staffing.invitation.dto;

import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.shared.security.SanitasPrincipal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record InvitationResponse(
        UUID id,
        UUID organisationId,
        UUID facilityId,
        UUID bookingId,
        UUID carerId,
        InvitationStatus status,
        String message,
        List<String> softExclusionReasons,
        Instant expiresAt,
        String invitedBy,
        Instant respondedAt,
        String responseReason,
        Instant createdAt,
        Instant updatedAt,
        BigDecimal offeredHourlyRate,
        Instant shiftStartTime,
        Instant shiftEndTime,
        String shiftLocation
) {
    public InvitationResponse {
        softExclusionReasons = softExclusionReasons == null ? List.of() : List.copyOf(softExclusionReasons);
    }

    public static InvitationResponse from(Invitation invitation, SanitasPrincipal principal) {
        boolean hideActorId = principal != null
                && !principal.isOrgAdmin()
                && !principal.isFacilityManager();
        return new InvitationResponse(
                invitation.getId(),
                invitation.getOrganisationId(),
                invitation.getFacilityId(),
                invitation.getBookingId(),
                invitation.getCarerId(),
                invitation.getStatus(),
                invitation.getMessage(),
                invitation.getSoftExclusionReasons(),
                invitation.getExpiresAt(),
                hideActorId ? null : invitation.getInvitedBy(),
                invitation.getRespondedAt(),
                invitation.getResponseReason(),
                invitation.getCreatedAt(),
                invitation.getUpdatedAt(),
                invitation.getOfferedHourlyRate(),
                invitation.getShiftStartTime(),
                invitation.getShiftEndTime(),
                invitation.getShiftLocation()
        );
    }
}
