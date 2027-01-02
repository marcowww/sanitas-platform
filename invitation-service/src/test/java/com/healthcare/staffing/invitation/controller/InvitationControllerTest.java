package com.healthcare.staffing.invitation.controller;

import com.healthcare.staffing.invitation.config.InvitationSecurityConfig;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.dto.InvitationDecision;
import com.healthcare.staffing.invitation.dto.InvitationResponse;
import com.healthcare.staffing.invitation.service.InvitationService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InvitationController.class)
@Import({InvitationSecurityConfig.class, InvitationApiExceptionHandler.class})
class InvitationControllerTest {

    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID CARER_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InvitationService invitationService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtWithRole(String role) {
        return jwt()
                .jwt(j -> {
                    j.subject("user-" + role.toLowerCase())
                            .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                            .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString());
                    if (SanitasJwtClaims.ROLE_FACILITY_MANAGER.equals(role)) {
                        j.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(FAC_ID.toString()));
                    }
                    if (SanitasJwtClaims.ROLE_CARER.equals(role)) {
                        j.claim(SanitasJwtClaims.CLAIM_CARER_ID, CARER_ID.toString());
                    }
                })
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Test
    void createInvitationReturns201AndRejectsInvalidTimestampFormatsWith400() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        Invitation inv = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("35.00"), "Please cover ward A",
                List.of("EXCEEDS_CARER_TRAVEL_RADIUS"), expiresAt, "user-facility_manager", createdAt);
        when(invitationService.createInvitation(any(), eq(bookingId), eq(CARER_ID),
                eq("Please cover ward A"), eq(expiresAt), eq(false), eq("idem-create-1")))
                .thenReturn(inv);

        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header("Idempotency-Key", "idem-create-1")
                        .header(CorrelationIds.HEADER_NAME, "corr-create-201")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "message": "Please cover ward A",
                                  "expiresAt": "2027-05-02T08:00:00Z"
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isCreated())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-create-201"))
                .andExpect(jsonPath("$.id").value(invitationId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.softExclusionReasons[0]").value("EXCEEDS_CARER_TRAVEL_RADIUS"))
                .andExpect(jsonPath("$.invitedBy").value("user-facility_manager"))
                .andExpect(jsonPath("$.expiresAt").value("2027-05-02T08:00:00Z"));

        // Numeric epoch timestamp rejected by StrictInstantDeserializer -> 400
        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "expiresAt": 1800000000000
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION));

        // Zone-less timestamp rejected -> 400
        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "expiresAt": "2027-05-02T08:00:00"
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION));
    }

    @Test
    void createInvitationForwardsDeclineWaitingFlagAndPropagatesCarersWaitingConflict() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        when(invitationService.createInvitation(any(), eq(bookingId), eq(CARER_ID),
                isNull(), isNull(), eq(false), isNull()))
                .thenThrow(new DownstreamServiceException(
                        "Carers are waiting for an answer on this shift",
                        409, false, ConflictReasonCodes.CARERS_WAITING, null));

        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s"
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARERS_WAITING));

        Invitation inv = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("35.00"), null, List.of(), expiresAt, "user-facility_manager", createdAt);
        when(invitationService.createInvitation(any(), eq(bookingId), eq(CARER_ID),
                isNull(), isNull(), eq(true), eq("idem-decline-waiting")))
                .thenReturn(inv);

        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header("Idempotency-Key", "idem-decline-waiting")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "declineWaiting": true
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(invitationId.toString()));
    }

    @Test
    void duplicatePendingUniqueConstraintMapsToDuplicatePendingReasonCode() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(invitationService.createInvitation(any(), eq(bookingId), eq(CARER_ID), any(), any(), eq(false), any()))
                .thenThrow(new DataIntegrityViolationException(
                        "ERROR: duplicate key value violates unique constraint \"uq_invitations_pending_booking_carer\""));

        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s"
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.DUPLICATE_PENDING_INVITATION));
    }

    @Test
    void getAndListEndpointsReturnExpectedResponsesAndHideInvitedByForCarer() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");
        Invitation inv = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("35.00"), "Welcome", List.of(), expiresAt, "fm-sub-secret", createdAt);

        when(invitationService.getInvitation(any(), eq(invitationId))).thenReturn(inv);
        when(invitationService.listCarerInvitations(any(), eq(CARER_ID), eq(InvitationStatus.PENDING), eq(0), eq(20)))
                .thenReturn(new PageResponse<>(
                        List.of(InvitationResponse.from(inv, null)), 0, 20, 1, 1, true, true));

        mockMvc.perform(get("/api/invitations/{id}", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(invitationId.toString()))
                .andExpect(jsonPath("$.invitedBy").isEmpty());

        mockMvc.perform(get("/api/invitations/carer/{carerId}", CARER_ID)
                        .param("status", "PENDING")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(invitationId.toString()))
                .andExpect(jsonPath("$.totalElements").value(1));

        when(invitationService.createInvitation(any(), any(), any(), any(), any(), eq(false), any()))
                .thenThrow(DomainConflictException.withReasonCode(ConflictReasonCodes.SHIFT_ALREADY_STARTED, "Too close"));
        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + CARER_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.SHIFT_ALREADY_STARTED));
    }

    @Test
    void createRunsAgainAfterLosingAKeyRaceSoTheCallerGetsTheWinningResult() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Invitation winner = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("35.00"), null, List.of(), Instant.parse("2027-05-02T08:00:00Z"),
                "user-facility_manager", Instant.parse("2027-05-01T08:00:00Z"));
        when(invitationService.createInvitation(any(), eq(bookingId), eq(CARER_ID), any(), any(), eq(false), eq("race-key")))
                .thenThrow(new DataIntegrityViolationException("duplicate key"))
                .thenReturn(winner);

        mockMvc.perform(post("/api/invitations")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header("Idempotency-Key", "race-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s"
                                }
                                """.formatted(bookingId, CARER_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(invitationId.toString()));
    }

    @Test
    void respondEndpointHandlesAcceptDeclineValidationErrorsUnknownOutcomeAndDeclineKeyRace() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        Invitation accepted = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("38.00"), null, List.of(), expiresAt, "fm-sub", createdAt);
        accepted.setStatus(InvitationStatus.ACCEPTED);
        accepted.setRespondedAt(createdAt.plusSeconds(300));

        when(invitationService.respondToInvitation(
                any(), eq(invitationId), eq(InvitationDecision.ACCEPT), isNull(), eq("resp-key-1")))
                .thenReturn(accepted);

        mockMvc.perform(post("/api/invitations/{id}/respond", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .header("Idempotency-Key", "resp-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.invitedBy").isEmpty());

        // Missing decision -> 400 validation error
        mockMvc.perform(post("/api/invitations/{id}/respond", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Facility manager cannot respond -> 403
        mockMvc.perform(post("/api/invitations/{id}/respond", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isForbidden());

        // Unknown outcome from downstream orchestration -> 500 with outcome=UNKNOWN
        when(invitationService.respondToInvitation(
                any(), eq(invitationId), eq(InvitationDecision.ACCEPT), isNull(), eq("resp-unknown")))
                .thenThrow(new DownstreamServiceException("Unknown assignment state", 500, true, null, null));

        mockMvc.perform(post("/api/invitations/{id}/respond", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .header("Idempotency-Key", "resp-unknown")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        // Decline race retries once on DataIntegrityViolationException when Idempotency-Key is present
        Invitation declined = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("38.00"), null, List.of(), expiresAt, "fm-sub", createdAt);
        declined.setStatus(InvitationStatus.DECLINED);
        when(invitationService.respondToInvitation(
                any(), eq(invitationId), eq(InvitationDecision.DECLINE), eq("Busy"), eq("dec-race")))
                .thenThrow(new DataIntegrityViolationException("duplicate key"))
                .thenReturn(declined);

        mockMvc.perform(post("/api/invitations/{id}/respond", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .header("Idempotency-Key", "dec-race")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"DECLINE\",\"reason\":\"Busy\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED"));
    }

    @Test
    void withdrawEndpointAllowsOptionalBodyEnforcesRoleAndRetriesKeyRace() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        Invitation withdrawn = new Invitation(
                invitationId, ORG_ID, FAC_ID, bookingId, CARER_ID,
                new BigDecimal("38.00"), null, List.of(), expiresAt, "fm-sub", createdAt);
        withdrawn.setStatus(InvitationStatus.WITHDRAWN);
        withdrawn.setResponseReason("Shift covered");

        when(invitationService.withdrawInvitation(any(), eq(invitationId), isNull(), isNull()))
                .thenReturn(withdrawn);

        // Bodyless withdraw works
        mockMvc.perform(post("/api/invitations/{id}/withdraw", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.invitedBy").value("fm-sub"));

        // Carer cannot withdraw -> 403
        mockMvc.perform(post("/api/invitations/{id}/withdraw", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden());

        // Key race retries once
        when(invitationService.withdrawInvitation(any(), eq(invitationId), eq("Shift covered"), eq("wd-race")))
                .thenThrow(new DataIntegrityViolationException("duplicate key"))
                .thenReturn(withdrawn);

        mockMvc.perform(post("/api/invitations/{id}/withdraw", invitationId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header("Idempotency-Key", "wd-race")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Shift covered\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
    }
}
