package com.healthcare.staffing.invitation.controller;

import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.dto.CreateInvitationRequest;
import com.healthcare.staffing.invitation.dto.InvitationResponse;
import com.healthcare.staffing.invitation.service.InvitationService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

@RestController
@RequestMapping("/api/invitations")
public class InvitationController {

    private final InvitationService invitationService;

    public InvitationController(InvitationService invitationService) {
        this.invitationService = invitationService;
    }

    @PostMapping
    public ResponseEntity<InvitationResponse> createInvitation(
            Authentication authentication,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @Valid @RequestBody CreateInvitationRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Invitation created;
        try {
            created = create(principal, request, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey == null) {
                throw e;
            }
            // Lost a race with a request using the same key or carer. The failed transaction has rolled
            // back, so run again: it now replays the winner, or reports the key or duplicate conflict.
            created = create(principal, request, idempotencyKey);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(InvitationResponse.from(created, principal));
    }

    private Invitation create(
            SanitasPrincipal principal, CreateInvitationRequest request, String idempotencyKey) {
        return invitationService.createInvitation(
                principal,
                request.getBookingId(),
                request.getCarerId(),
                request.getMessage(),
                request.getExpiresAt(),
                idempotencyKey);
    }

    @GetMapping("/{invitationId}")
    public ResponseEntity<InvitationResponse> getInvitation(
            Authentication authentication,
            @PathVariable UUID invitationId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Invitation invitation = invitationService.getInvitation(principal, invitationId);
        return ResponseEntity.ok(InvitationResponse.from(invitation, principal));
    }

    @GetMapping("/carer/{carerId}")
    public ResponseEntity<PageResponse<InvitationResponse>> listCarerInvitations(
            Authentication authentication,
            @PathVariable UUID carerId,
            @RequestParam(required = false) InvitationStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        return ResponseEntity.ok(invitationService.listCarerInvitations(principal, carerId, status, page, size));
    }

    @GetMapping("/shift/{bookingId}")
    public ResponseEntity<PageResponse<InvitationResponse>> listShiftInvitations(
            Authentication authentication,
            @PathVariable UUID bookingId,
            @RequestParam(required = false) InvitationStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        return ResponseEntity.ok(invitationService.listShiftInvitations(principal, bookingId, status, page, size));
    }
}
