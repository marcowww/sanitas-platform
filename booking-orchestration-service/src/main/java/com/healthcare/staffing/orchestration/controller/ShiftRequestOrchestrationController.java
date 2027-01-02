package com.healthcare.staffing.orchestration.controller;

import com.healthcare.staffing.orchestration.dto.ShiftRequestView;
import com.healthcare.staffing.orchestration.service.ShiftRequestOrchestrationService;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Public orchestrator endpoints for carers taking shifts and managers answering requests (#80).
 */
@RestController
@RequestMapping("/api/booking-orchestration/shift-requests")
public class ShiftRequestOrchestrationController {

    private final ShiftRequestOrchestrationService shiftRequestOrchestrationService;

    public ShiftRequestOrchestrationController(ShiftRequestOrchestrationService shiftRequestOrchestrationService) {
        this.shiftRequestOrchestrationService = shiftRequestOrchestrationService;
    }

    @PostMapping
    public ResponseEntity<ShiftRequestView> takeShift(
            Authentication authentication,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @Valid @RequestBody TakeShiftRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        ShiftRequestView view = shiftRequestOrchestrationService.takeShift(
                principal,
                request.bookingId(),
                request.carerId(),
                request.termsVersion(),
                idempotencyKey);
        return ResponseEntity.ok(view);
    }

    @PostMapping("/{requestId}/withdraw")
    public ResponseEntity<ShiftRequestView> withdrawShiftRequest(
            Authentication authentication,
            @PathVariable UUID requestId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        return ResponseEntity.ok(shiftRequestOrchestrationService.withdrawShiftRequest(principal, requestId));
    }

    @PostMapping("/{requestId}/accept")
    public ResponseEntity<ShiftRequestView> acceptShiftRequest(
            Authentication authentication,
            @PathVariable UUID requestId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        return ResponseEntity.ok(shiftRequestOrchestrationService.acceptShiftRequest(principal, requestId));
    }

    @PostMapping("/{requestId}/decline")
    public ResponseEntity<ShiftRequestView> declineShiftRequest(
            Authentication authentication,
            @PathVariable UUID requestId,
            @Valid @RequestBody(required = false) DeclineShiftRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        String reason = request != null ? request.reason() : null;
        return ResponseEntity.ok(shiftRequestOrchestrationService.declineShiftRequest(principal, requestId, reason));
    }

    public record TakeShiftRequest(
            @NotNull(message = "bookingId is required") UUID bookingId,
            UUID carerId,
            @NotNull(message = "termsVersion is required") Long termsVersion
    ) {
    }

    public record DeclineShiftRequest(
            @Size(max = 500, message = "reason must be at most 500 characters") String reason
    ) {
        /** Keeps free-text decline reasons out of logs. */
        @Override
        public String toString() {
            return "DeclineShiftRequest[hasReason=" + (reason != null && !reason.isBlank()) + "]";
        }
    }
}
