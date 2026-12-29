package com.healthcare.staffing.invitation.config;

import com.healthcare.staffing.invitation.controller.InvitationApiExceptionHandler;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.logging.CorrelationIdServletFilter;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InvitationSecurityConfigTest.StubInvitationController.class)
@Import({
        InvitationSecurityConfigTest.StubInvitationController.class,
        InvitationSecurityConfig.class,
        InvitationApiExceptionHandler.class,
        CorrelationIdServletFilter.class
})
class InvitationSecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @RestController
    @RequestMapping("/api/invitations")
    static class StubInvitationController {
        @PostMapping
        String create() {
            return "created";
        }

        @PostMapping("/{id}/respond")
        String respond(@PathVariable UUID id) {
            return "responded:" + id;
        }

        @PostMapping("/{id}/withdraw")
        String withdraw(@PathVariable UUID id) {
            return "withdrawn:" + id;
        }

        @GetMapping("/shift/{bookingId}")
        String listByShift(@PathVariable UUID bookingId) {
            return "shift:" + bookingId;
        }

        @GetMapping("/carer/{carerId}")
        String listByCarer(@PathVariable UUID carerId) {
            return "carer:" + carerId;
        }

        @GetMapping("/conflict-sample")
        String conflictSample() {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.DUPLICATE_PENDING_INVITATION,
                    "A pending invitation already exists for this carer and shift");
        }
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtWithRole(String role) {
        return jwt()
                .jwt(j -> j.subject("user-" + role.toLowerCase())
                        .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                        .claim(SanitasJwtClaims.CLAIM_ORG_ID, UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Test
    void enforcesAuthenticationAndRoleBoundariesOnInvitationRoutes() throws Exception {
        UUID id = UUID.randomUUID();

        // Unauthenticated fails closed with 401 RFC 9457 ProblemDetail
        mockMvc.perform(post("/api/invitations"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // CARER cannot create, withdraw, or list shift invitations -> 403
        mockMvc.perform(post("/api/invitations").with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/invitations/{id}/withdraw", id).with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/invitations/shift/{id}", id).with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden());

        // FACILITY_MANAGER can create, withdraw, and list shift invitations, but cannot respond as carer
        mockMvc.perform(post("/api/invitations").with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/invitations/{id}/withdraw", id).with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/invitations/shift/{id}", id).with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/invitations/{id}/respond", id).with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isForbidden());

        // CARER can respond and view carer inbox
        mockMvc.perform(post("/api/invitations/{id}/respond", id).with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/invitations/carer/{id}", id).with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk());
    }

    @Test
    void exceptionHandlerEmitsReasonCodeOnConflictProblemDetail() throws Exception {
        mockMvc.perform(get("/api/invitations/conflict-sample")
                        .header(CorrelationIds.HEADER_NAME, "corr-inv-conflict-1")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isConflict())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-inv-conflict-1"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.DUPLICATE_PENDING_INVITATION))
                .andExpect(jsonPath("$.correlationId").value("corr-inv-conflict-1"));
    }

    @Test
    void correlationIdFilterEchoesHeaderOnUnauthorizedAndAuthorizedResponses() throws Exception {
        mockMvc.perform(post("/api/invitations")
                        .header(CorrelationIds.HEADER_NAME, "corr-inv-unauth-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-inv-unauth-401"))
                .andExpect(jsonPath("$.correlationId").value("corr-inv-unauth-401"));

        mockMvc.perform(post("/api/invitations")
                        .header(CorrelationIds.HEADER_NAME, "corr-inv-ok-200")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-inv-ok-200"));
    }
}
