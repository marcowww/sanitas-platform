package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.service.InvitationLockService;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.StrictInstantDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.UUID;

/** Only for invitation-service; see BookingSecurityConfig. */
@RestController
@RequestMapping("/api/invitation-locks")
public class InvitationLockController {

    private final InvitationLockService service;

    public InvitationLockController(InvitationLockService service) {
        this.service = service;
    }

    @PutMapping("/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void lock(
            Authentication authentication, @PathVariable UUID invitationId, @Valid @RequestBody LockRequest body) {
        service.lock(SanitasPrincipal.fromAuthentication(authentication), invitationId, body.bookingId(),
                body.carerId(), body.expiresAt(), body.termsVersion(), Boolean.TRUE.equals(body.declineWaiting()));
    }

    @PostMapping("/{invitationId}/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(
            Authentication authentication, @PathVariable UUID invitationId, @Valid @RequestBody ReleaseRequest body) {
        service.release(SanitasPrincipal.fromAuthentication(authentication), invitationId,
                body.bookingId(), body.carerId());
    }

    public record LockRequest(
            @NotNull(message = "bookingId is required") UUID bookingId,
            @NotNull(message = "carerId is required") UUID carerId,
            @NotNull(message = "expiresAt is required")
            @JsonDeserialize(using = StrictInstantDeserializer.class) Instant expiresAt,
            Long termsVersion,
            Boolean declineWaiting
    ) {
    }

    public record ReleaseRequest(
            @NotNull(message = "bookingId is required") UUID bookingId,
            @NotNull(message = "carerId is required") UUID carerId
    ) {
    }
}
