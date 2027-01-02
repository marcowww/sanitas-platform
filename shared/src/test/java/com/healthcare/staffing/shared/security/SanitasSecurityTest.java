package com.healthcare.staffing.shared.security;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SanitasSecurityTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void jwtAuthenticationConverterExtractsRolesAndScopes() {
        Jwt jwt = Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("user-123")
                .claim("roles", List.of("org_admin", "FACILITY_MANAGER"))
                .claim("scope", "openid internal:orchestrate")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();

        var token = new SanitasJwtAuthenticationConverter().convert(jwt);
        assertEquals("user-123", token.getName());
        Set<String> authorities = token.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
        assertTrue(authorities.contains("ROLE_ORG_ADMIN"));
        assertTrue(authorities.contains("ROLE_FACILITY_MANAGER"));
        assertTrue(authorities.contains("SCOPE_openid"));
        assertTrue(authorities.contains("SCOPE_internal:orchestrate"));
    }

    @Test
    void securityProblemHandlersWriteRfc9457JsonFor401And403() throws Exception {
        var handlers = new SanitasSecurityProblemHandlers();
        var req = new MockHttpServletRequest("POST", "/api/bookings");

        var res401 = new MockHttpServletResponse();
        handlers.commence(req, res401, new BadCredentialsException("raw token secret"));
        assertEquals(401, res401.getStatus());
        assertTrue(res401.getContentType().startsWith("application/problem+json"));
        assertTrue(res401.getContentAsString().contains(ApiProblemDetails.TYPE_UNAUTHORIZED));
        assertFalse(res401.getContentAsString().contains("raw token secret"));

        var res403 = new MockHttpServletResponse();
        handlers.handle(req, res403, new AccessDeniedException("internal role detail"));
        assertEquals(403, res403.getStatus());
        assertTrue(res403.getContentType().startsWith("application/problem+json"));
        assertTrue(res403.getContentAsString().contains(ApiProblemDetails.TYPE_FORBIDDEN));
        assertFalse(res403.getContentAsString().contains("internal role detail"));
    }

    @Test
    void dualJwtFilterBlocksDirectUserBypassAndAllowsValidDualJwtOrReconciler() throws Exception {
        JwtDecoder decoder = mock(JwtDecoder.class);
        var filter = new DualJwtServiceAuthorizationFilter(
                decoder, req -> req.getRequestURI().endsWith("/book"));

        // 1. Unauthenticated caller passes through so Spring Security returns 401
        var unauthReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        var unauthRes = new MockHttpServletResponse();
        FilterChain chain1 = mock(FilterChain.class);
        filter.doFilter(unauthReq, unauthRes, chain1);
        verify(chain1).doFilter(unauthReq, unauthRes);

        // 2. Authenticated user WITHOUT X-Service-Authorization -> 403 Forbidden
        Jwt userJwt = Jwt.withTokenValue("user-tok").header("alg", "RS256").subject("u1").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(userJwt, List.of(new SimpleGrantedAuthority("ROLE_ORG_ADMIN")), "u1"));
        var directReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        var directRes = new MockHttpServletResponse();
        FilterChain chain2 = mock(FilterChain.class);
        filter.doFilter(directReq, directRes, chain2);
        assertEquals(403, directRes.getStatus());
        verifyNoInteractions(chain2);

        // 3. Invalid X-Service-Authorization -> 403 Forbidden
        when(decoder.decode("bad-m2m")).thenThrow(new JwtException("invalid signature"));
        var badM2mReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        badM2mReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer bad-m2m");
        var badM2mRes = new MockHttpServletResponse();
        FilterChain chain3 = mock(FilterChain.class);
        filter.doFilter(badM2mReq, badM2mRes, chain3);
        assertEquals(403, badM2mRes.getStatus());
        verifyNoInteractions(chain3);

        // 4. Service token lacking internal:orchestrate scope -> 403 Forbidden
        Jwt wrongScopeJwt = Jwt.withTokenValue("wrong-scope").header("alg", "RS256")
                .subject("other-svc").claim("scope", "read:only").build();
        when(decoder.decode("wrong-scope")).thenReturn(wrongScopeJwt);
        var wrongScopeReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        wrongScopeReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer wrong-scope");
        var wrongScopeRes = new MockHttpServletResponse();
        FilterChain chain4 = mock(FilterChain.class);
        filter.doFilter(wrongScopeReq, wrongScopeRes, chain4);
        assertEquals(403, wrongScopeRes.getStatus());
        verifyNoInteractions(chain4);

        // 5. Valid M2M service token with internal:orchestrate -> allowed
        Jwt validM2mJwt = Jwt.withTokenValue("good-m2m").header("alg", "RS256")
                .subject("booking-orchestration-service").claim("scope", "internal:orchestrate").build();
        when(decoder.decode("good-m2m")).thenReturn(validM2mJwt);
        var dualReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        dualReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer good-m2m");
        var dualRes = new MockHttpServletResponse();
        FilterChain chain5 = mock(FilterChain.class);
        filter.doFilter(dualReq, dualRes, chain5);
        verify(chain5).doFilter(dualReq, dualRes);

        // 6. Background system reconciler carrying internal:reconcile in Authorization -> allowed directly
        Jwt reconcilerJwt = Jwt.withTokenValue("rec-tok").header("alg", "RS256").subject("sanitas-reconciler").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(reconcilerJwt,
                        List.of(new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)),
                        "sanitas-reconciler"));
        var recReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        var recRes = new MockHttpServletResponse();
        FilterChain chain6 = mock(FilterChain.class);
        filter.doFilter(recReq, recRes, chain6);
        verify(chain6).doFilter(recReq, recRes);

        // 7. Hybrid user token carrying BOTH roles and internal:reconcile -> 403 Forbidden
        Jwt hybridJwt = Jwt.withTokenValue("hybrid-tok").header("alg", "RS256")
                .subject("misconfigured-user")
                .claim("roles", List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim("scope", SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(hybridJwt,
                        List.of(
                                new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_ORG_ADMIN),
                                new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)),
                        "misconfigured-user"));
        var hybridReq = new MockHttpServletRequest("POST", "/api/bookings/1/book");
        var hybridRes = new MockHttpServletResponse();
        FilterChain chain7 = mock(FilterChain.class);
        filter.doFilter(hybridReq, hybridRes, chain7);
        assertEquals(403, hybridRes.getStatus());
        verifyNoInteractions(chain7);
    }

    @Test
    void problemHandlersEmitFlatRfc9457JsonWithCorrelationIdAndTimestamp() throws Exception {
        SanitasSecurityProblemHandlers handlers = new SanitasSecurityProblemHandlers();
        var req = new MockHttpServletRequest("GET", "/api/bookings");
        var res = new MockHttpServletResponse();

        handlers.commence(req, res, new org.springframework.security.authentication.InsufficientAuthenticationException("secret-token-should-not-leak"));

        assertEquals(401, res.getStatus());
        assertEquals("application/problem+json;charset=UTF-8", res.getContentType());
        String headerCorrelationId = res.getHeader("X-Correlation-Id");
        assertNotNull(headerCorrelationId);
        tools.jackson.databind.JsonNode root = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(res.getContentAsString());
        assertEquals(com.healthcare.staffing.shared.error.ApiProblemDetails.TYPE_UNAUTHORIZED, root.get("type").asString());
        assertEquals("Unauthorized", root.get("title").asString());
        assertEquals(401, root.get("status").asInt());
        assertEquals("/api/bookings", root.get("instance").asString());
        assertEquals(headerCorrelationId, root.get("correlationId").asString());
        assertNotNull(root.get("timestamp"));
        assertFalse(root.has("properties"));
        assertFalse(res.getContentAsString().contains("secret-token-should-not-leak"));
    }

    @Test
    void invitationAssignScopeValidatesServiceTokenAndRejectsHybridUserTokens() {
        JwtDecoder decoder = mock(JwtDecoder.class);

        Jwt validInvitationJwt = Jwt.withTokenValue("inv-m2m").header("alg", "RS256")
                .subject("invitation-service")
                .claim("client_id", "invitation-service")
                .claim("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
                .build();
        when(decoder.decode("inv-m2m")).thenReturn(validInvitationJwt);

        var validReq = new MockHttpServletRequest("POST", "/api/booking-orchestration/assign-carer");
        validReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer inv-m2m");
        assertTrue(DualJwtServiceAuthorizationFilter.hasValidServiceToken(
                validReq, decoder, SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN));
        assertFalse(DualJwtServiceAuthorizationFilter.hasValidServiceToken(
                validReq, decoder, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE));

        SanitasPrincipal invPrincipal = SanitasPrincipal.fromJwt(validInvitationJwt);
        assertTrue(invPrincipal.isSystemInvitationService());
        assertEquals("SYSTEM:invitation-service", invPrincipal.auditActor());

        Jwt hybridInvitationJwt = Jwt.withTokenValue("hybrid-inv").header("alg", "RS256")
                .subject("carer-1")
                .claim("roles", List.of(SanitasJwtClaims.ROLE_CARER))
                .claim("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
                .build();
        when(decoder.decode("hybrid-inv")).thenReturn(hybridInvitationJwt);

        var hybridReq = new MockHttpServletRequest("POST", "/api/booking-orchestration/assign-carer");
        hybridReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer hybrid-inv");
        assertFalse(DualJwtServiceAuthorizationFilter.hasValidServiceToken(
                hybridReq, decoder, SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN));
        assertThrows(com.healthcare.staffing.shared.error.DomainForbiddenException.class,
                () -> SanitasPrincipal.fromJwt(hybridInvitationJwt));
    }

    @Test
    void invitationLockScopeSupportsDualJwtAndRoleFreeDirectM2mRulesIndependently() throws Exception {
        JwtDecoder decoder = mock(JwtDecoder.class);

        // Manager lock acquisition requires Dual-JWT with internal:invitation-lock (no direct M2M bypass)
        var dualOnlyFilter = new DualJwtServiceAuthorizationFilter(
                decoder,
                req -> req.getRequestURI().endsWith("/invitation-locks"),
                SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK,
                Set.of());

        Jwt lockM2mJwt = Jwt.withTokenValue("lock-m2m").header("alg", "RS256")
                .subject("invitation-service")
                .claim("client_id", "invitation-service")
                .claim("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK)
                .build();
        when(decoder.decode("lock-m2m")).thenReturn(lockM2mJwt);

        SanitasPrincipal lockerPrincipal = SanitasPrincipal.fromJwt(lockM2mJwt);
        assertFalse(lockerPrincipal.isSystemInvitationService());
        assertTrue(lockerPrincipal.isSystemInvitationLocker());
        assertEquals("SYSTEM:invitation-service", lockerPrincipal.auditActor());

        // Direct M2M token on Dual-JWT-only filter is rejected with 403 (even if sent in both headers)
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(lockM2mJwt,
                        List.of(new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK)),
                        "invitation-service"));
        var directLockReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks");
        var directLockRes = new MockHttpServletResponse();
        FilterChain rejectedChain = mock(FilterChain.class);
        dualOnlyFilter.doFilter(directLockReq, directLockRes, rejectedChain);
        assertEquals(403, directLockRes.getStatus());
        verifyNoInteractions(rejectedChain);

        var bothHeadersM2mReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks");
        bothHeadersM2mReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer lock-m2m");
        var bothHeadersM2mRes = new MockHttpServletResponse();
        FilterChain rejectedBothHeadersChain = mock(FilterChain.class);
        dualOnlyFilter.doFilter(bothHeadersM2mReq, bothHeadersM2mRes, rejectedBothHeadersChain);
        assertEquals(403, bothHeadersM2mRes.getStatus());
        verifyNoInteractions(rejectedBothHeadersChain);

        // Manager Dual-JWT with internal:invitation-lock is permitted
        Jwt managerJwt = Jwt.withTokenValue("mgr-tok").header("alg", "RS256").subject("fm-1").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(managerJwt,
                        List.of(new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER)),
                        "fm-1"));
        var dualLockReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks");
        dualLockReq.addHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer lock-m2m");
        var dualLockRes = new MockHttpServletResponse();
        FilterChain allowedDualChain = mock(FilterChain.class);
        dualOnlyFilter.doFilter(dualLockReq, dualLockRes, allowedDualChain);
        verify(allowedDualChain).doFilter(dualLockReq, dualLockRes);

        // Lock release / backfill filter allows role-free direct M2M with internal:invitation-lock,
        // rejects direct internal:reconcile, and rejects hybrid user+scope tokens
        var directM2mFilter = new DualJwtServiceAuthorizationFilter(
                decoder,
                req -> req.getRequestURI().endsWith("/invitation-locks/release"),
                SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK,
                Set.of(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK));

        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(lockM2mJwt,
                        List.of(new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK)),
                        "invitation-service"));
        var releaseReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks/release");
        var releaseRes = new MockHttpServletResponse();
        FilterChain releaseChain = mock(FilterChain.class);
        directM2mFilter.doFilter(releaseReq, releaseRes, releaseChain);
        verify(releaseChain).doFilter(releaseReq, releaseRes);

        // Reconciler scope cannot bypass an invitation-lock-only filter
        Jwt reconcilerJwt = Jwt.withTokenValue("rec-tok").header("alg", "RS256").subject("reconciler").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(reconcilerJwt,
                        List.of(new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)),
                        "reconciler"));
        var wrongScopeReleaseReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks/release");
        var wrongScopeReleaseRes = new MockHttpServletResponse();
        FilterChain wrongScopeChain = mock(FilterChain.class);
        directM2mFilter.doFilter(wrongScopeReleaseReq, wrongScopeReleaseRes, wrongScopeChain);
        assertEquals(403, wrongScopeReleaseRes.getStatus());
        verifyNoInteractions(wrongScopeChain);

        // Hybrid user token carrying internal:invitation-lock + role is rejected by both filter and SanitasPrincipal
        Jwt hybridLockJwt = Jwt.withTokenValue("hybrid-lock").header("alg", "RS256")
                .subject("mgr-hybrid")
                .claim("roles", List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim("scope", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK)
                .build();
        assertThrows(com.healthcare.staffing.shared.error.DomainForbiddenException.class,
                () -> SanitasPrincipal.fromJwt(hybridLockJwt));
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(hybridLockJwt,
                        List.of(
                                new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER),
                                new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK)),
                        "mgr-hybrid"));
        var hybridReleaseReq = new MockHttpServletRequest("POST", "/api/bookings/1/invitation-locks/release");
        var hybridReleaseRes = new MockHttpServletResponse();
        FilterChain hybridChain = mock(FilterChain.class);
        directM2mFilter.doFilter(hybridReleaseReq, hybridReleaseRes, hybridChain);
        assertEquals(403, hybridReleaseRes.getStatus());
        verifyNoInteractions(hybridChain);
    }
}
