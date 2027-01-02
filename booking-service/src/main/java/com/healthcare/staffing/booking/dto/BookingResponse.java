package com.healthcare.staffing.booking.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.TimesheetStatus;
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
        @JsonInclude(JsonInclude.Include.NON_NULL) String completedBy,
        TimesheetStatus timesheetStatus,
        Instant actualStartTime,
        Instant actualEndTime,
        Integer breakMinutes,
        BigDecimal workedHours,
        String timesheetNotes,
        String timesheetAdjustmentReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) String timesheetSubmittedBy,
        Instant timesheetSubmittedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String timesheetConfirmedBy,
        Instant timesheetConfirmedAt,
        long termsVersion
) {
    public BookingResponse {
        requiredQualifications = requiredQualifications == null ? List.of() : List.copyOf(requiredQualifications);
    }

    public static BookingResponse from(Booking booking) {
        return build(booking, true, null);
    }

    /**
     * Builds a caller-appropriate booking response. A non-administrative {@code CARER} does not receive
     * other users' JWT subjects: internal actor identifiers ({@code createdBy}, {@code updatedBy},
     * {@code bookedBy}, {@code cancelledBy}, {@code completedBy}) are omitted, and the timesheet actors
     * are included only when they are the caller.
     */
    public static BookingResponse from(Booking booking, SanitasPrincipal principal) {
        if (principal != null
                && !principal.isSystemReconciler()
                && !principal.isOrgAdmin()
                && !principal.isFacilityManager()) {
            return build(booking, false, principal.subject());
        }
        return from(booking);
    }

    private static BookingResponse build(Booking booking, boolean includeActors, String selfSubject) {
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
                includeActors ? booking.getCreatedBy() : null,
                includeActors ? booking.getUpdatedBy() : null,
                includeActors ? booking.getBookedBy() : null,
                includeActors ? booking.getCancelledBy() : null,
                includeActors ? booking.getCompletedBy() : null,
                booking.getTimesheetStatus(),
                booking.getActualStartTime(),
                booking.getActualEndTime(),
                booking.getBreakMinutes(),
                booking.getWorkedHours(),
                booking.getTimesheetNotes(),
                booking.getTimesheetAdjustmentReason(),
                visibleActor(booking.getTimesheetSubmittedBy(), includeActors, selfSubject),
                booking.getTimesheetSubmittedAt(),
                visibleActor(booking.getTimesheetConfirmedBy(), includeActors, selfSubject),
                booking.getTimesheetConfirmedAt(),
                booking.getTermsVersion()
        );
    }

    private static String visibleActor(String actor, boolean includeActors, String selfSubject) {
        return includeActors || (actor != null && actor.equals(selfSubject)) ? actor : null;
    }
}
