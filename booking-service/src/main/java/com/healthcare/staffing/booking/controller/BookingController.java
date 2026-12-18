package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import com.healthcare.staffing.shared.util.StrictBigDecimalDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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
    public ResponseEntity<BookingResponse> createBooking(@Valid @RequestBody CreateBookingRequest request) {
        Booking booking = bookingService.createBooking(
            request.getFacilityId(),
            request.getShift(),
            request.getStartTime(),
            request.getEndTime(),
            request.getGrade(),
            request.getHourlyRate(),
            request.getLocation(),
            request.getSpecialRequirements(),
            request.getRequiredQualifications()
        );
        
        return ResponseEntity.status(HttpStatus.CREATED).body(BookingResponse.from(booking));
    }

    @PutMapping("/{bookingId}")
    public ResponseEntity<BookingResponse> updateBooking(@PathVariable UUID bookingId,
                                               @Valid @RequestBody UpdateBookingRequest request) {
        Booking booking = bookingService.updateBooking(bookingId, request.getUpdates(), request.getModificationReason());
        return ResponseEntity.ok(BookingResponse.from(booking));
    }

    @PostMapping("/{bookingId}/cancel")
    public ResponseEntity<Void> cancelBooking(@PathVariable UUID bookingId,
                                            @Valid @RequestBody CancelBookingRequest request) {
        bookingService.cancelBooking(bookingId, request.getCancellationReason(), request.getCancelledBy());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/book")
    public ResponseEntity<Void> bookCarer(
            @PathVariable UUID bookingId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @Valid @RequestBody BookCarerRequest request) {
        String normalizedIdempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        bookingService.bookCarer(bookingId, request.getCarerId(), request.getBookedBy(), normalizedIdempotencyKey);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/pullout")
    public ResponseEntity<Void> pulloutCarer(
            @PathVariable UUID bookingId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @RequestHeader(value = IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, required = false) String expectedAssignmentToken,
            @Valid @RequestBody PulloutCarerRequest request) {
        String normalizedIdempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        String normalizedAssignmentToken = IdempotencyKeys.normalizeOptionalAssignmentToken(expectedAssignmentToken);
        bookingService.pulloutCarer(
                bookingId,
                request.getCarerId(),
                request.getPulloutReason(),
                request.getPulloutBy(),
                normalizedIdempotencyKey,
                normalizedAssignmentToken);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{bookingId}/complete")
    public ResponseEntity<BookingResponse> completeBooking(@PathVariable UUID bookingId) {
        Booking booking = bookingService.completeBooking(bookingId);
        return ResponseEntity.ok(BookingResponse.from(booking));
    }

    @GetMapping("/{bookingId}")
    public ResponseEntity<BookingResponse> getBooking(@PathVariable UUID bookingId) {
        Booking booking = bookingService.getBooking(bookingId);
        return ResponseEntity.ok(BookingResponse.from(booking));
    }

    @GetMapping
    public ResponseEntity<PageResponse<BookingResponse>> getAllBookings(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResponse<BookingResponse> bookings = bookingService.getBookings(page, size);
        return ResponseEntity.ok(bookings);
    }

    // Request DTOs
    public static class CreateBookingRequest {
        @NotNull(message = "facilityId is required")
        private UUID facilityId;

        @NotBlank(message = "shift is required")
        @Size(max = 64, message = "shift must be at most 64 characters")
        private String shift;

        @NotNull(message = "startTime is required")
        private LocalDateTime startTime;

        @NotNull(message = "endTime is required")
        private LocalDateTime endTime;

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

        // Getters and Setters
        public UUID getFacilityId() { return facilityId; }
        public void setFacilityId(UUID facilityId) { this.facilityId = facilityId; }

        public String getShift() { return shift; }
        public void setShift(String shift) { this.shift = shift; }

        public LocalDateTime getStartTime() { return startTime; }
        public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }

        public LocalDateTime getEndTime() { return endTime; }
        public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }

        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }

        public BigDecimal getHourlyRate() { return hourlyRate; }
        public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }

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

        @NotBlank(message = "cancelledBy is required")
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

        @NotBlank(message = "bookedBy is required")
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

        @NotBlank(message = "pulloutBy is required")
        @Size(max = 255, message = "pulloutBy must be at most 255 characters")
        private String pulloutBy;

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public String getPulloutReason() { return pulloutReason; }
        public void setPulloutReason(String pulloutReason) { this.pulloutReason = pulloutReason; }

        public String getPulloutBy() { return pulloutBy; }
        public void setPulloutBy(String pulloutBy) { this.pulloutBy = pulloutBy; }
    }
}
