package com.healthcare.staffing.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;

/**
 * Enforces ADR-0001 Dual-JWT service-to-service authorization on internal coordination
 * endpoints (such as /book, /pullout, /availability/block, /availability/unblock):
 * <ul>
 *   <li>Unauthenticated requests pass through to Spring Security's 401 entry point.</li>
 *   <li>System/background M2M callers whose primary Bearer token carries
 *       {@code internal:reconcile} and zero user {@code roles} are permitted directly.</li>
 *   <li>User-initiated calls must ALSO present a valid {@code X-Service-Authorization: Bearer <m2m-jwt>}
 *       carrying {@code internal:orchestrate} and zero user {@code roles}; direct end-user bypass
 *       returns 403 Forbidden.</li>
 * </ul>
 */
public class DualJwtServiceAuthorizationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(DualJwtServiceAuthorizationFilter.class);

    private final JwtDecoder jwtDecoder;
    private final RequestMatcher protectedRequestMatcher;
    private final String requiredServiceScope;

    public DualJwtServiceAuthorizationFilter(
            JwtDecoder jwtDecoder,
            RequestMatcher protectedRequestMatcher) {
        this(jwtDecoder, protectedRequestMatcher, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE);
    }

    public DualJwtServiceAuthorizationFilter(
            JwtDecoder jwtDecoder,
            RequestMatcher protectedRequestMatcher,
            String requiredServiceScope) {
        this.jwtDecoder = Objects.requireNonNull(jwtDecoder, "jwtDecoder must not be null");
        this.protectedRequestMatcher = Objects.requireNonNull(protectedRequestMatcher, "protectedRequestMatcher must not be null");
        if (requiredServiceScope == null || requiredServiceScope.isBlank()) {
            throw new IllegalArgumentException("requiredServiceScope must not be blank");
        }
        this.requiredServiceScope = requiredServiceScope;
    }

    /**
     * Validates that an incoming HTTP request carries a signed {@code X-Service-Authorization: Bearer <m2m-jwt>}
     * header containing {@code requiredScope} and zero user {@code roles}.
     */
    public static boolean hasValidServiceToken(
            HttpServletRequest request,
            JwtDecoder jwtDecoder,
            String requiredScope) {
        if (request == null || jwtDecoder == null || requiredScope == null || requiredScope.isBlank()) {
            return false;
        }
        String rawServiceHeader = request.getHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER);
        if (rawServiceHeader == null || !rawServiceHeader.startsWith(SanitasJwtClaims.BEARER_PREFIX)) {
            return false;
        }
        String serviceToken = rawServiceHeader.substring(SanitasJwtClaims.BEARER_PREFIX.length()).trim();
        if (serviceToken.isEmpty()) {
            return false;
        }
        try {
            Jwt serviceJwt = jwtDecoder.decode(serviceToken);
            return SanitasJwtClaims.hasScope(serviceJwt, requiredScope)
                    && SanitasJwtClaims.extractRoles(serviceJwt).isEmpty();
        } catch (JwtException e) {
            return false;
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !protectedRequestMatcher.matches(request);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            // Let Spring Security's AuthorizationFilter + AuthenticationEntryPoint emit 401 Unauthorized
            filterChain.doFilter(request, response);
            return;
        }

        // Background/system M2M callers (e.g., durable saga reconciliation #9) carry internal:reconcile
        // directly, and must never also carry user roles.
        boolean hasReconcileScope = authentication.getAuthorities().stream()
                .anyMatch(a -> SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE.equals(a.getAuthority()));
        if (hasReconcileScope) {
            if (hasAnyUserRole(authentication)) {
                log.warn("Rejected call to internal coordination endpoint {} {} (user token carries internal:reconcile scope)",
                        request.getMethod(), request.getRequestURI());
                SanitasSecurityProblemHandlers.writeForbidden(
                        request, response, "Invalid service authorization token");
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        String rawServiceHeader = request.getHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER);
        if (rawServiceHeader == null || !rawServiceHeader.startsWith(SanitasJwtClaims.BEARER_PREFIX)) {
            log.warn("Rejected direct call to internal coordination endpoint {} {} (missing service token)",
                    request.getMethod(), request.getRequestURI());
            SanitasSecurityProblemHandlers.writeForbidden(
                    request, response, "Direct access to internal coordination endpoints is not permitted");
            return;
        }

        String serviceToken = rawServiceHeader.substring(SanitasJwtClaims.BEARER_PREFIX.length()).trim();
        if (serviceToken.isEmpty()) {
            log.warn("Rejected call to internal coordination endpoint {} {} (blank service token)",
                    request.getMethod(), request.getRequestURI());
            SanitasSecurityProblemHandlers.writeForbidden(
                    request, response, "Invalid service authorization token");
            return;
        }

        try {
            Jwt serviceJwt = jwtDecoder.decode(serviceToken);
            if (!SanitasJwtClaims.hasScope(serviceJwt, requiredServiceScope)) {
                log.warn("Rejected call to internal coordination endpoint {} {} (service token lacks required scope)",
                        request.getMethod(), request.getRequestURI());
                SanitasSecurityProblemHandlers.writeForbidden(
                        request, response, "Service token lacks required orchestration scope");
                return;
            }
            if (!SanitasJwtClaims.extractRoles(serviceJwt).isEmpty()) {
                log.warn("Rejected call to internal coordination endpoint {} {} (user token presented as service token)",
                        request.getMethod(), request.getRequestURI());
                SanitasSecurityProblemHandlers.writeForbidden(
                        request, response, "Invalid service authorization token");
                return;
            }
        } catch (JwtException e) {
            log.warn("Rejected call to internal coordination endpoint {} {} (service token validation failed)",
                    request.getMethod(), request.getRequestURI());
            SanitasSecurityProblemHandlers.writeForbidden(
                    request, response, "Invalid or expired service authorization token");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private static boolean hasAnyUserRole(Authentication authentication) {
        boolean hasRoleAuthority = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority() != null && a.getAuthority().startsWith("ROLE_"));
        if (hasRoleAuthority) {
            return true;
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuth && jwtAuth.getToken() != null) {
            return !SanitasJwtClaims.extractRoles(jwtAuth.getToken()).isEmpty();
        }
        return false;
    }
}
