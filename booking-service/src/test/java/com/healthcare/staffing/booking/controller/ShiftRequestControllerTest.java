package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.config.BookingSecurityConfig;
import com.healthcare.staffing.booking.service.InvitationLockService;
import com.healthcare.staffing.booking.service.ShiftRequestService;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.booking.service.ShiftSettingsService;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Who may call what over HTTP, and which bodies are refused. */
@WebMvcTest({ShiftRequestController.class, InvitationLockController.class, ShiftSettingsController.class})
@Import({BookingApiExceptionHandler.class, BookingSecurityConfig.class})
class ShiftRequestControllerTest {

    private static final String ORG = "11111111-1111-1111-1111-111111111111";
    private static final String ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";

    @Autowired MockMvc mockMvc;
    @MockitoBean ShiftRequestService requestService;
    @MockitoBean InvitationLockService lockService;
    @MockitoBean ShiftSettingsService settingsService;
    @MockitoBean JwtDecoder jwtDecoder;

    @BeforeEach
    void serviceTokens() {
        for (String scope : List.of(SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE,
                SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)) {
            when(jwtDecoder.decode(scope)).thenReturn(Jwt.withTokenValue(scope).header("alg", "RS256")
                    .subject("service").claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "service")
                    .claim(SanitasJwtClaims.CLAIM_SCOPE, scope)
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build());
        }
    }

    /** CARER, FACILITY_MANAGER, ORG_ADMIN, or a service's scope. */
    private static RequestPostProcessor caller(String who) {
        boolean service = who.startsWith("internal:");
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority((service ? "SCOPE_" : "ROLE_") + who));
        return jwt().authorities(authorities).jwt(token -> {
            token.subject("caller");
            if (service) {
                token.claim(SanitasJwtClaims.CLAIM_SCOPE, who).claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "service");
            } else {
                token.claim(SanitasJwtClaims.CLAIM_ROLES, List.of(who)).claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG)
                        .claim(SanitasJwtClaims.CLAIM_CARER_ID, ID)
                        .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(ID));
            }
        });
    }

    private static final String ANY_BODY = """
            {"bookingId":"%1$s","carerId":"%1$s","termsVersion":0,"attempt":1,"ending":"WITHDRAWN",
             "expiresAt":"2027-05-01T08:00:00Z"}""".formatted(ID);

    private int call(String method, String path, String who, String serviceToken) throws Exception {
        MockHttpServletRequestBuilder call = request(HttpMethod.valueOf(method), path.replace("{id}", ID))
                .contentType(MediaType.APPLICATION_JSON)
                .content(path.startsWith("/api/shift-settings") ? "{}" : ANY_BODY);
        if (!"nobody".equals(who)) {
            call.with(caller(who));
        }
        if (serviceToken != null) {
            call.header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceToken);
        }
        return mockMvc.perform(call).andReturn().getResponse().getStatus();
    }

    @ParameterizedTest(name = "{2} {3} → {4}: {0} {1}")
    @CsvSource({
            // Steps of a request: the user's own token and the orchestrator's, always both
            "POST, /api/shift-requests, CARER, internal:orchestrate, 200",
            "POST, /api/shift-requests, CARER, , 403",
            "POST, /api/shift-requests, CARER, internal:invitation-lock, 403",
            "POST, /api/shift-requests, FACILITY_MANAGER, internal:orchestrate, 403",
            "POST, /api/shift-requests, internal:reconcile, , 403",
            "POST, /api/shift-requests, internal:orchestrate, internal:orchestrate, 403",
            "POST, /api/shift-requests, nobody, internal:orchestrate, 401",
            "POST, /api/shift-requests/{id}/reserve, CARER, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/reserve, CARER, , 403",
            "POST, /api/shift-requests/{id}/choose, FACILITY_MANAGER, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/choose, FACILITY_MANAGER, , 403",
            "POST, /api/shift-requests/{id}/choose, CARER, internal:orchestrate, 403",
            "POST, /api/shift-requests/{id}/confirm, ORG_ADMIN, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/confirm, ORG_ADMIN, , 403",
            "POST, /api/shift-requests/{id}/confirm, CARER, internal:orchestrate, 403",
            "POST, /api/shift-requests/{id}/confirm, internal:reconcile, , 403",
            "POST, /api/shift-requests/{id}/end, CARER, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/end, FACILITY_MANAGER, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/end, FACILITY_MANAGER, , 403",
            "POST, /api/shift-requests/{id}/end, internal:reconcile, , 403",
            "POST, /api/shift-requests/{id}/released, CARER, internal:orchestrate, 200",
            "POST, /api/shift-requests/{id}/released, CARER, , 403",
            "POST, /api/shift-requests/{id}/released, internal:reconcile, , 200",
            // The repair job alone
            "GET, /api/shift-requests/unfinished, internal:reconcile, , 200",
            "GET, /api/shift-requests/unfinished, ORG_ADMIN, internal:reconcile, 403",
            "POST, /api/shift-requests/{id}/repair, internal:reconcile, , 200",
            "POST, /api/shift-requests/{id}/repair, ORG_ADMIN, internal:orchestrate, 403",
            // Reading
            "GET, /api/shift-requests, CARER, , 200",
            "GET, /api/shift-requests/{id}, FACILITY_MANAGER, , 200",
            "GET, /api/shift-requests, internal:reconcile, , 403",
            "GET, /api/shift-requests, VERIFIER, , 403",
            "GET, /api/shift-requests/options?bookingId={id}, CARER, , 200",
            "GET, /api/shift-requests/options?bookingId={id}, ORG_ADMIN, , 403",
            // Locks for invitations
            "PUT, /api/invitation-locks/{id}, FACILITY_MANAGER, internal:invitation-lock, 204",
            "PUT, /api/invitation-locks/{id}, internal:invitation-lock, , 204",
            "PUT, /api/invitation-locks/{id}, FACILITY_MANAGER, , 403",
            "PUT, /api/invitation-locks/{id}, FACILITY_MANAGER, internal:orchestrate, 403",
            "PUT, /api/invitation-locks/{id}, CARER, internal:invitation-lock, 403",
            "PUT, /api/invitation-locks/{id}, internal:reconcile, , 403",
            "POST, /api/invitation-locks/{id}/release, internal:invitation-lock, , 204",
            "POST, /api/invitation-locks/{id}/release, ORG_ADMIN, internal:invitation-lock, 403",
            "POST, /api/invitation-locks/{id}/release, internal:reconcile, , 403",
            // Settings
            "GET, /api/shift-settings, FACILITY_MANAGER, , 200",
            "PUT, /api/shift-settings, ORG_ADMIN, , 200",
            "GET, /api/shift-settings, CARER, , 403",
            "PUT, /api/shift-settings, internal:reconcile, , 403",
            // Anything else here stays closed
            "DELETE, /api/shift-requests/{id}, ORG_ADMIN, , 403",
            "POST, /api/shift-requests/{id}/confirm/, ORG_ADMIN, , 403",
            "GET, /api/invitation-locks/{id}, ORG_ADMIN, , 403",
    })
    void onlyTheRightCallers(String method, String path, String who, String serviceToken, int expected)
            throws Exception {
        assertEquals(expected, call(method, path, who, serviceToken));
        if (expected >= 400) {
            verifyNoInteractions(requestService, lockService, settingsService);
        }
    }

    private MockHttpServletRequestBuilder asManager(MockHttpServletRequestBuilder call, String body) {
        return call.with(caller("FACILITY_MANAGER")).contentType(MediaType.APPLICATION_JSON).content(body)
                .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer internal:orchestrate");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"way\":\"HOLD\",\"holdMinute\":30}",
            "{\"holdMinutes\":14}",
            "{\"holdMinutes\":2881}",
            "{\"shortNoticeHoldMinutes\":721}",
            "{\"applicationMinutes\":59}",
            "{\"latestMinutesBeforeStart\":0}",
            "{\"maxApplicantsPerShift\":51}",
            "{\"maxWaitingPerCarer\":6}",
            "{\"way\":\"SOMETIMES\"}",
    })
    void settingsOutsideTheirRangeAndMistypedNamesAreRefused(String body) throws Exception {
        mockMvc.perform(asManager(put("/api/shift-settings"), body)).andExpect(status().isBadRequest());
        verifyNoInteractions(settingsService);
    }

    @Test
    void aDeclineReasonHasALimitAndReachesTheService() throws Exception {
        String path = "/api/shift-requests/" + ID + "/end";
        mockMvc.perform(asManager(post(path), "{\"ending\":\"DECLINED\",\"reason\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asManager(post(path), "{\"ending\":\"DECLINED\",\"reason\":\"Too far\"}"))
                .andExpect(status().isOk());
        verify(requestService).end(any(), eq(UUID.fromString(ID)), eq(Ending.DECLINED), eq(null), eq("Too far"));
        mockMvc.perform(asManager(post(path), "{}")).andExpect(status().isBadRequest());
    }

    @Test
    void refusalsCarryTheirReasonAndABusyShiftSaysTryAgain() throws Exception {
        String path = "/api/shift-requests/" + ID + "/confirm";
        when(requestService.confirm(any(), any(), anyInt()))
                .thenThrow(DomainConflictException.withReasonCode(ConflictReasonCodes.REQUEST_EXPIRED, "Expired"))
                .thenThrow(new PessimisticLockingFailureException("canceling statement due to lock timeout"));
        mockMvc.perform(asManager(post(path), "{\"attempt\":1}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value("REQUEST_EXPIRED"));
        // Not a 409: the orchestrator takes that as a final answer, and stops trying and cleaning up
        mockMvc.perform(asManager(post(path), "{\"attempt\":1}")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reasonCode").value("TRY_AGAIN_SHORTLY"));
    }
}
