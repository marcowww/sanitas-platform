package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.dto.TimesheetEntry;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import com.healthcare.staffing.shared.util.StrictBigDecimalDeserializer;
import com.healthcare.staffing.shared.util.StrictInstantDeserializer;
import com.healthcare.staffing.shared.util.StrictIntegerDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingService bookingService;

    @Autowired
    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    public ResponseEntity<BookingResponse> createBooking(
            Authentication authentication,
            @Valid @RequestBody CreateBookingRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Booking booking = bookingService.createBooking(
                principal,
                request.getOrganisationId(),
                request.getFacilityId(),
                request.getShift(),
                request.getStartTime(),
                request.getEndTime(),
                request.getGrade(),
                request.getHourlyRate(),
                request.getLocation(),
                request.getLatitude(),
                request.getLongitude(),
                request.getSpecialRequirements(),
                request.getRequiredQualifications());

        return ResponseEntity.status(HttpStatus.CREATED).body(BookingResponse.from(booking));
    }

    @PutMapping("/{bookingId}")
    public ResponseEntity<BookingResponse> updateBooking(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @Valid @RequestBody UpdateBookingRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Booking booking = bookingService.updateBooking(
                principal, bookingId, request.getUpdates(), request.getModificationReason());
        return ResponseEntity.ok(BookingResponse.from(booking));
    }

    @PostMapping("/{bookingId}/cancel")
    public ResponseEntity<Void> cancelBooking(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @Valid @RequestBody CancelBookingRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        bookingService.cancelBooking(principal, bookingId, request.getCancellationReason());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/book")
    public ResponseEntity<Void> bookCarer(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @Valid @RequestBody BookCarerRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        String normalizedIdempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        bookingService.bookCarer(principal, bookingId, request.getCarerId(), normalizedIdempotencyKey);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/pullout")
    public ResponseEntity<Void> pulloutCarer(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @RequestHeader(value = IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, required = false) String expectedAssignmentToken,
            @Valid @RequestBody PulloutCarerRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        String normalizedIdempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        String normalizedAssignmentToken = IdempotencyKeys.normalizeOptionalAssignmentToken(expectedAssignmentToken);
        bookingService.pulloutCarer(
                principal,
                bookingId,
                request.getCarerId(),
                request.getPulloutReason(),
                normalizedIdempotencyKey,
                normalizedAssignmentToken);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/worked-hours")
    public ResponseEntity<BookingResponse> submitWorkedHours(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @Valid @RequestBody WorkedHoursRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Booking booking = bookingService.submitWorkedHours(principal, bookingId, request.toEntry());
        return ResponseEntity.ok(BookingResponse.from(booking, principal));
    }

    @PostMapping("/{bookingId}/complete")
    public ResponseEntity<BookingResponse> completeBooking(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @Valid @RequestBody(required = false) CompleteBookingRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Booking booking = bookingService.completeBooking(
                principal,
                bookingId,
                request == null ? TimesheetEntry.empty() : request.toEntry(),
                request == null ? null : request.getAdjustmentReason());
        return ResponseEntity.ok(BookingResponse.from(booking));
    }

    @GetMapping("/{bookingId}")
    public ResponseEntity<BookingResponse> getBooking(
            Authentication authentication,
            @PathVariable UUID bookingId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Booking booking = bookingService.getBooking(principal, bookingId);
        return ResponseEntity.ok(BookingResponse.from(booking, principal));
    }

    @GetMapping
    public ResponseEntity<PageResponse<BookingResponse>> getAllBookings(
            Authentication authentication,
            @RequestParam(required = false) Booking.BookingStatus status,
            @RequestParam(defaultValue = "false") boolean assignedToMe,
            @RequestParam(required = false) UUID assignedCarerId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        PageResponse<BookingResponse> bookings = bookingService.getBookings(
                principal, status, assignedToMe, assignedCarerId, page, size);
        return ResponseEntity.ok(bookings);
    }

    // Request DTOs
    public static class CreateBookingRequest {
        /**
         * Optional organisationId; when supplied, must match the authenticated caller's {@code org_id} claim.
         */
        private UUID organisationId;

        @NotNull(message = "facilityId is required")
        private UUID facilityId;

        @NotBlank(message = "shift is required")
        @Size(max = 64, message = "shift must be at most 64 characters")
        private String shift;

        @NotNull(message = "startTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant startTime;

        @NotNull(message = "endTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant endTime;

        @NotBlank(message = "grade is required")
        @Size(max = 64, message = "grade must be at most 64 characters")
        private String grade;

        @NotNull(message = "hourlyRate is required")
        @DecimalMin(value = "0.01", message = "hourlyRate must be positive")
        @Digits(integer = 36, fraction = 2, message = "hourlyRate must have at most 2 decimal places")
        @JsonDeserialize(using = StrictBigDecimalDeserializer.class)
        private BigDecimal hourlyRate;

        @NotBlank(message = "location is required")
        @Size(max = 255, message = "location must be at most 255 characters")
        private String location;

        @DecimalMin(value = "-90.0", message = "latitude must be between -90.0 and 90.0")
        @DecimalMax(value = "90.0", message = "latitude must be between -90.0 and 90.0")
        private Double latitude;

        @DecimalMin(value = "-180.0", message = "longitude must be between -180.0 and 180.0")
        @DecimalMax(value = "180.0", message = "longitude must be between -180.0 and 180.0")
        private Double longitude;

        @Size(max = 255, message = "specialRequirements must be at most 255 characters")
        private String specialRequirements;

        @Size(max = 50, message = "requiredQualifications must have at most 50 entries")
        private List<@NotBlank(message = "qualification must not be blank") @Size(max = 100, message = "qualification must be at most 100 characters") String> requiredQualifications;

        @AssertTrue(message = "endTime must be after startTime")
        public boolean isTimeRangeValid() {
            if (startTime == null || endTime == null) {
                return true;
            }
            return endTime.isAfter(startTime);
        }

        @AssertTrue(message = "latitude and longitude must either both be provided or both be omitted")
        public boolean isCoordinatePairValid() {
            return (latitude == null) == (longitude == null);
        }

        // Getters and Setters
        public UUID getOrganisationId() { return organisationId; }
        public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

        public UUID getFacilityId() { return facilityId; }
        public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

        public String getShift() { return shift; }
        public void setShift(String shift) { this.shift = shift; }

        public Instant getStartTime() { return startTime; }
        public void setStartTime(Instant startTime) { this.startTime = startTime; }

        public Instant getEndTime() { return endTime; }
        public void setEndTime(Instant endTime) { this.endTime = endTime; }

        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }

        public BigDecimal getHourlyRate() { return hourlyRate; }
        public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }

        public Double getLatitude() { return latitude; }
        public void setLatitude(Double latitude) { this.latitude = latitude; }

        public Double getLongitude() { return longitude; }
        public void setLongitude(Double longitude) { this.longitude = longitude; }

        public String getSpecialRequirements() { return specialRequirements; }
        public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

        public List<String> getRequiredQualifications() { return requiredQualifications; }
        public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }
    }

    public static class UpdateBookingRequest {
        @NotNull(message = "updates is required")
        @Valid
        private BookingUpdates updates;

        @Size(max = 500, message = "modificationReason must be at most 500 characters")
        private String modificationReason;

        public BookingUpdates getUpdates() { return updates; }
        public void setUpdates(BookingUpdates updates) { this.updates = updates; }

        public String getModificationReason() { return modificationReason; }
        public void setModificationReason(String modificationReason) { this.modificationReason = modificationReason; }
    }

    public static class CancelBookingRequest {
        @NotBlank(message = "cancellationReason is required")
        @Size(max = 500, message = "cancellationReason must be at most 500 characters")
        private String cancellationReason;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub} or {@code SYSTEM:<client_id>}) (PF-34 / #26).
         */
        @Size(max = 255, message = "cancelledBy must be at most 255 characters")
        private String cancelledBy;

        public String getCancellationReason() { return cancellationReason; }
        public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }

        public String getCancelledBy() { return cancelledBy; }
        public void setCancelledBy(String cancelledBy) { this.cancelledBy = cancelledBy; }
    }

    public static class BookCarerRequest {
        @NotNull(message = "carerId is required")
        private UUID carerId;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub} or {@code SYSTEM:<client_id>}) (PF-34 / #26).
         */
        @Size(max = 255, message = "bookedBy must be at most 255 characters")
        private String bookedBy;

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public String getBookedBy() { return bookedBy; }
        public void setBookedBy(String bookedBy) { this.bookedBy = bookedBy; }
    }

    public static class PulloutCarerRequest {
        @NotNull(message = "carerId is required")
        private UUID carerId;

        @NotBlank(message = "pulloutReason is required")
        @Size(max = 500, message = "pulloutReason must be at most 500 characters")
        private String pulloutReason;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub} or {@code SYSTEM:<client_id>}) (PF-34 / #26).
         */
        @Size(max = 255, message = "pulloutBy must be at most 255 characters")
        private String pulloutBy;

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public String getPulloutReason() { return pulloutReason; }
        public void setPulloutReason(String pulloutReason) { this.pulloutReason = pulloutReason; }

        public String getPulloutBy() { return pulloutBy; }
        public void setPulloutBy(String pulloutBy) { this.pulloutBy = pulloutBy; }
    }

    public static class WorkedHoursRequest {
        @NotNull(message = "actualStartTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant actualStartTime;

        @NotNull(message = "actualEndTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant actualEndTime;

        @NotNull(message = "breakMinutes is required")
        @Min(value = 0, message = "breakMinutes must not be negative")
        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        private Integer breakMinutes;

        @Size(max = 500, message = "notes must be at most 500 characters")
        private String notes;

        TimesheetEntry toEntry() {
            return new TimesheetEntry(actualStartTime, actualEndTime, breakMinutes, notes);
        }

        public Instant getActualStartTime() { return actualStartTime; }
        public void setActualStartTime(Instant actualStartTime) { this.actualStartTime = actualStartTime; }

        public Instant getActualEndTime() { return actualEndTime; }
        public void setActualEndTime(Instant actualEndTime) { this.actualEndTime = actualEndTime; }

        public Integer getBreakMinutes() { return breakMinutes; }
        public void setBreakMinutes(Integer breakMinutes) { this.breakMinutes = breakMinutes; }

        public String getNotes() { return notes; }
        public void setNotes(String notes) { this.notes = notes; }
    }

    public static class CompleteBookingRequest {
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant actualStartTime;

        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant actualEndTime;

        @Min(value = 0, message = "breakMinutes must not be negative")
        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        private Integer breakMinutes;

        @Size(max = 500, message = "notes must be at most 500 characters")
        private String notes;

        @Size(max = 500, message = "adjustmentReason must be at most 500 characters")
        private String adjustmentReason;

        TimesheetEntry toEntry() {
            return new TimesheetEntry(actualStartTime, actualEndTime, breakMinutes, notes);
        }

        public Instant getActualStartTime() { return actualStartTime; }
        public void setActualStartTime(Instant actualStartTime) { this.actualStartTime = actualStartTime; }

        public Instant getActualEndTime() { return actualEndTime; }
        public void setActualEndTime(Instant actualEndTime) { this.actualEndTime = actualEndTime; }

        public Integer getBreakMinutes() { return breakMinutes; }
        public void setBreakMinutes(Integer breakMinutes) { this.breakMinutes = breakMinutes; }

        public String getNotes() { return notes; }
        public void setNotes(String notes) { this.notes = notes; }

        public String getAdjustmentReason() { return adjustmentReason; }
        public void setAdjustmentReason(String adjustmentReason) { this.adjustmentReason = adjustmentReason; }
    }
}
