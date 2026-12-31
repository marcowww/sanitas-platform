package com.healthcare.staffing.devauth;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.security.SanitasJwtAuthenticationConverter;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class DevAuthServerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtDecoder jwtDecoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void servesOidcDiscoveryMetadataAndPublicRsaJwks() throws Exception {
        mockMvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issuer").value("http://127.0.0.1:8009"))
                .andExpect(jsonPath("$.jwks_uri").value("http://127.0.0.1:8009/oauth2/jwks"))
                .andExpect(jsonPath("$.token_endpoint").value("http://127.0.0.1:8009/oauth2/token"));

        mockMvc.perform(get("/.well-known/oauth-authorization-server"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issuer").value("http://127.0.0.1:8009"));

        mockMvc.perform(get("/oauth2/jwks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
                .andExpect(jsonPath("$.keys[0].n").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].e").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].d").doesNotExist());
    }

    @Test
    void mintsClientCredentialsJwtWithOrchestratorScopeAndZeroRoles() throws Exception {
        String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                "booking-orchestration-service:local-dev-orchestrator-secret"
                        .getBytes(StandardCharsets.UTF_8));

        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .header("Authorization", basicAuth)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.access_token").isNotEmpty())
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("access_token")
                .asString();

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertEquals("RS256", decoded.getHeaders().get("alg"));
        assertEquals("http://127.0.0.1:8009", decoded.getIssuer().toString());
        assertEquals("booking-orchestration-service", decoded.getSubject());
        assertTrue(SanitasJwtClaims.extractScopes(decoded).contains(SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE));
        assertTrue(SanitasJwtClaims.extractRoles(decoded).isEmpty());
    }

    @Test
    void mintsClientCredentialsJwtWithReconcilerScopeMatchingOrchestratorDefaultClientId() throws Exception {
        String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                "booking-orchestration-reconciler:local-dev-reconciler-secret"
                        .getBytes(StandardCharsets.UTF_8));

        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .header("Authorization", basicAuth)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.access_token").isNotEmpty())
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("access_token")
                .asString();

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertEquals("booking-orchestration-reconciler", decoded.getSubject());
        assertTrue(SanitasJwtClaims.extractScopes(decoded).contains(SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE));
        assertTrue(SanitasJwtClaims.extractRoles(decoded).isEmpty());
        SanitasPrincipal principal = SanitasPrincipal.fromJwt(decoded);
        assertTrue(principal.isSystemReconciler());
        assertEquals("SYSTEM:booking-orchestration-reconciler", principal.auditActor());
    }

    @Test
    void mintsClientCredentialsJwtWithInvitationAssignScopeAndZeroRoles() throws Exception {
        String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                "invitation-service:local-dev-invitation-secret"
                        .getBytes(StandardCharsets.UTF_8));

        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .header("Authorization", basicAuth)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.access_token").isNotEmpty())
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("access_token")
                .asString();

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertEquals("RS256", decoded.getHeaders().get("alg"));
        assertEquals("http://127.0.0.1:8009", decoded.getIssuer().toString());
        assertEquals("invitation-service", decoded.getSubject());
        assertTrue(SanitasJwtClaims.extractScopes(decoded).contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN));
        assertTrue(SanitasJwtClaims.extractRoles(decoded).isEmpty());
        SanitasPrincipal principal = SanitasPrincipal.fromJwt(decoded);
        assertTrue(principal.isSystemInvitationService());
        assertEquals("SYSTEM:invitation-service", principal.auditActor());
    }

    @Test
    void mintsClientCredentialsJwtWithInvitationLockScopeOnlyForInvitationClient() throws Exception {
        String invitationBasicAuth = "Basic " + Base64.getEncoder().encodeToString(
                "invitation-service:local-dev-invitation-secret"
                        .getBytes(StandardCharsets.UTF_8));

        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .header("Authorization", invitationBasicAuth)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.access_token").isNotEmpty())
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("access_token")
                .asString();

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertEquals("invitation-service", decoded.getSubject());
        assertTrue(SanitasJwtClaims.extractScopes(decoded).contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK));
        assertTrue(SanitasJwtClaims.extractRoles(decoded).isEmpty());
        SanitasPrincipal principal = SanitasPrincipal.fromJwt(decoded);
        assertFalse(principal.isSystemInvitationService());
        assertTrue(principal.isSystemInvitationLocker());
        assertEquals("SYSTEM:invitation-service", principal.auditActor());

        String orchestratorBasicAuth = "Basic " + Base64.getEncoder().encodeToString(
                "booking-orchestration-service:local-dev-orchestrator-secret"
                        .getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(post("/oauth2/token")
                        .header("Authorization", orchestratorBasicAuth)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials")
                        .param("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mintsSignedUserJwtAndDecodesViaSanitasJwtAuthenticationConverter() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID facilityId1 = UUID.randomUUID();
        UUID facilityId2 = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String subject = UUID.randomUUID().toString();

        String requestBody = objectMapper.writeValueAsString(Map.of(
                "sub", subject,
                "roles", List.of("ORG_ADMIN", "FACILITY_MANAGER"),
                "orgId", orgId,
                "facilityIds", List.of(facilityId1, facilityId2),
                "carerId", carerId,
                "expiresInSeconds", 1800
        ));

        MvcResult result = mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.expires_in").value(1800))
                .andExpect(jsonPath("$.access_token").isNotEmpty())
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("access_token")
                .asString();

        Jwt decoded = jwtDecoder.decode(accessToken);
        assertEquals("RS256", decoded.getHeaders().get("alg"));
        assertEquals("http://127.0.0.1:8009", decoded.getIssuer().toString());
        assertEquals(subject, decoded.getSubject());
        assertEquals(orgId.toString(), decoded.getClaimAsString(SanitasJwtClaims.CLAIM_ORG_ID));
        assertEquals(
                List.of(facilityId1.toString(), facilityId2.toString()),
                decoded.getClaimAsStringList(SanitasJwtClaims.CLAIM_FACILITY_IDS));
        assertEquals(carerId.toString(), decoded.getClaimAsString(SanitasJwtClaims.CLAIM_CARER_ID));
        assertTrue(SanitasJwtClaims.extractScopes(decoded).isEmpty());

        var authentication = new SanitasJwtAuthenticationConverter().convert(decoded);
        assertNotNull(authentication);
        assertEquals(subject, authentication.getName());
        Set<String> authorities = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
        assertTrue(authorities.contains("ROLE_ORG_ADMIN"));
        assertTrue(authorities.contains("ROLE_FACILITY_MANAGER"));
        assertFalse(authorities.contains(SanitasJwtClaims.AUTHORITY_SCOPE_ORCHESTRATE));
        assertFalse(authorities.contains(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE));
        assertFalse(authorities.contains(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_ASSIGN));
        assertFalse(authorities.contains(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK));
    }

    @Test
    void rejectsInvalidRolesAndEmptyRolesWithBadRequest() throws Exception {
        String invalidRolePayload = objectMapper.writeValueAsString(Map.of(
                "roles", List.of("SUPER_ADMIN")
        ));

        mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidRolePayload))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400));

        String internalScopeAsRolePayload = objectMapper.writeValueAsString(Map.of(
                "roles", List.of(SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE)
        ));

        mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(internalScopeAsRolePayload))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION));

        String invitationScopeAsRolePayload = objectMapper.writeValueAsString(Map.of(
                "roles", List.of(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
        ));

        mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invitationScopeAsRolePayload))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION));

        String invitationLockScopeAsRolePayload = objectMapper.writeValueAsString(Map.of(
                "roles", List.of(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK)
        ));

        mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invitationLockScopeAsRolePayload))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION));

        String emptyRolesPayload = objectMapper.writeValueAsString(Map.of(
                "roles", List.of()
        ));

        mockMvc.perform(post("/dev/tokens")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyRolesPayload))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void allowsHealthAndDeniesUnexposedRoutes() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/dev/tokens"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/unknown-endpoint"))
                .andExpect(status().isForbidden());
    }
}
