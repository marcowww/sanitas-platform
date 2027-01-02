package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.dto.ShiftRequestOptions;
import com.healthcare.staffing.booking.dto.ShiftRequestResponse;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.service.ShiftRequestService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Carers and managers only read here. Every POST comes from the orchestrator, which checks the carer
 * and blocks their time first; see BookingSecurityConfig for who may call what.
 */
@RestController
@RequestMapping("/api/shift-requests")
public class ShiftRequestController {

    private final ShiftRequestService service;

    public ShiftRequestController(ShiftRequestService service) {
        this.service = service;
    }

    @GetMapping
    public PageResponse<ShiftRequestResponse> list(
            Authentication authentication,
            @RequestParam(required = false) UUID bookingId,
            @RequestParam(required = false) UUID facilityId,
            @RequestParam(required = false) ShiftRequest.State state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(principal(authentication), bookingId, facilityId, state, page, size);
    }

    @GetMapping("/{requestId}")
    public ShiftRequestResponse get(Authentication authentication, @PathVariable UUID requestId) {
        return service.get(principal(authentication), requestId);
    }

    @GetMapping("/options")
    public ShiftRequestOptions options(Authentication authentication, @RequestParam UUID bookingId) {
        return service.options(principal(authentication), bookingId);
    }

    @PostMapping
    public ShiftRequestTicket create(
            Authentication authentication,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @Valid @RequestBody CreateRequest body) {
        return service.create(
                principal(authentication), body.bookingId(), body.carerId(), body.termsVersion(), idempotencyKey);
    }

    @PostMapping("/{requestId}/reserve")
    public ShiftRequestTicket reserve(
            Authentication authentication, @PathVariable UUID requestId, @Valid @RequestBody AttemptRequest body) {
        return service.reserve(principal(authentication), requestId, body.attempt());
    }

    @PostMapping("/{requestId}/choose")
    public ShiftRequestTicket choose(Authentication authentication, @PathVariable UUID requestId) {
        return service.choose(principal(authentication), requestId);
    }

    @PostMapping("/{requestId}/confirm")
    public ShiftRequestTicket confirm(
            Authentication authentication, @PathVariable UUID requestId, @Valid @RequestBody AttemptRequest body) {
        return service.confirm(principal(authentication), requestId, body.attempt());
    }

    @PostMapping("/{requestId}/end")
    public ShiftRequestTicket end(
            Authentication authentication, @PathVariable UUID requestId, @Valid @RequestBody EndRequest body) {
        return service.end(principal(authentication), requestId, body.ending(), body.attempt(), body.reason());
    }

    @PostMapping("/{requestId}/released")
    public ShiftRequestTicket released(
            Authentication authentication, @PathVariable UUID requestId, @Valid @RequestBody AttemptRequest body) {
        return service.released(principal(authentication), requestId, body.attempt());
    }

    @GetMapping("/unfinished")
    public PageResponse<ShiftRequestTicket> unfinished(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size) {
        return service.unfinished(principal(authentication), page, size);
    }

    @PostMapping("/{requestId}/repair")
    public ShiftRequestTicket repair(
            Authentication authentication, @PathVariable UUID requestId, @Valid @RequestBody AttemptRequest body) {
        return service.repair(principal(authentication), requestId, body.attempt());
    }

    private static SanitasPrincipal principal(Authentication authentication) {
        return SanitasPrincipal.fromAuthentication(authentication);
    }

    public record CreateRequest(
            @NotNull(message = "bookingId is required") UUID bookingId,
            @NotNull(message = "carerId is required") UUID carerId,
            @NotNull(message = "termsVersion is required") Long termsVersion
    ) {
    }

    public record AttemptRequest(@NotNull(message = "attempt is required") Integer attempt) {
    }

    public record EndRequest(
            @NotNull(message = "ending is required") ShiftRequestService.Ending ending,
            Integer attempt,
            @Size(max = 500, message = "reason must be at most 500 characters") String reason
    ) {
        /** Keeps the free-text reason, which may contain personal data, out of logs. */
        @Override
        public String toString() {
            return "EndRequest[ending=" + ending + ", attempt=" + attempt + "]";
        }
    }
}
