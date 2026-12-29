package com.healthcare.staffing.orchestration.controller;

import com.healthcare.staffing.orchestration.dto.AssignCarerRequest;
import com.healthcare.staffing.orchestration.service.BookingOrchestrationService;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/booking-orchestration")
public class BookingOrchestrationController {

    private static final Logger logger = LoggerFactory.getLogger(BookingOrchestrationController.class);

    private final BookingOrchestrationService orchestrationService;

    @Autowired
    public BookingOrchestrationController(BookingOrchestrationService orchestrationService) {
        this.orchestrationService = orchestrationService;
    }

    @PostMapping("/assign-carer")
    public ResponseEntity<Map<String, Object>> assignCarer(
            Authentication authentication,
            @Valid @RequestBody AssignCarerRequest request,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey) {
        logger.info("Received carer assignment request");
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);

        orchestrationService.assignCarerToBooking(
                principal,
                request.getBookingId(),
                request.getCarerId(),
                idempotencyKey);

        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "Carer successfully assigned to booking");
        response.put("bookingId", request.getBookingId());
        response.put("carerId", request.getCarerId());

        logger.info("Successfully completed carer assignment");

        return ResponseEntity.ok(response);
    }

    @PostMapping("/remove-carer")
    public ResponseEntity<Map<String, Object>> removeCarer(
            Authentication authentication,
            @Valid @RequestBody RemoveCarerRequest request,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey) {
        logger.info("Received carer removal request");
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);

        orchestrationService.removeCarerFromBooking(
                principal,
                request.getBookingId(),
                request.getCarerId(),
                request.getPulloutReason(),
                idempotencyKey);

        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "Carer successfully removed from booking");
        response.put("bookingId", request.getBookingId());
        response.put("carerId", request.getCarerId());

        logger.info("Successfully completed carer removal");

        return ResponseEntity.ok(response);
    }

    @PostMapping("/cancel-booking")
    public ResponseEntity<Map<String, Object>> cancelBooking(
            Authentication authentication,
            @Valid @RequestBody OrchestratedCancelBookingRequest request,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey) {
        logger.info("Received orchestrated booking cancellation request");
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);

        UUID releasedCarerId = orchestrationService.cancelBooking(
                principal,
                request.getBookingId(),
                request.getCancellationReason(),
                idempotencyKey);

        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "Booking successfully cancelled");
        response.put("bookingId", request.getBookingId());
        if (releasedCarerId != null) {
            response.put("releasedCarerId", releasedCarerId);
        }

        logger.info("Successfully completed orchestrated booking cancellation");

        return ResponseEntity.ok(response);
    }

    // Health check endpoint
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        Map<String, String> response = new HashMap<>();
        response.put("status", "UP");
        response.put("service", "booking-orchestration-service");
        return ResponseEntity.ok(response);
    }

    public static class OrchestratedCancelBookingRequest {
        @NotNull(message = "bookingId is required")
        private UUID bookingId;

        @NotBlank(message = "cancellationReason is required")
        @Size(max = 500, message = "cancellationReason must be at most 500 characters")
        private String cancellationReason;

        public OrchestratedCancelBookingRequest() {}

        public UUID getBookingId() { return bookingId; }
        public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

        public String getCancellationReason() { return cancellationReason; }
        public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }
    }

    // Remove carer request DTO
    public static class RemoveCarerRequest {
        @NotNull(message = "bookingId is required")
        private UUID bookingId;

        @NotNull(message = "carerId is required")
        private UUID carerId;

        @NotBlank(message = "pulloutReason is required")
        @Size(max = 500, message = "pulloutReason must be at most 500 characters")
        private String pulloutReason;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub}) (PF-34 / #26).
         */
        @Size(max = 255, message = "pulloutBy must be at most 255 characters")
        private String pulloutBy;

        public RemoveCarerRequest() {}

        public UUID getBookingId() { return bookingId; }
        public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public String getPulloutReason() { return pulloutReason; }
        public void setPulloutReason(String pulloutReason) { this.pulloutReason = pulloutReason; }

        public String getPulloutBy() { return pulloutBy; }
        public void setPulloutBy(String pulloutBy) { this.pulloutBy = pulloutBy; }
    }
}
