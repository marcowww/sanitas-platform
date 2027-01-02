package com.healthcare.staffing.orchestration.config;

import com.healthcare.staffing.shared.security.DualJwtServiceAuthorizationFilter;
import com.healthcare.staffing.shared.security.SanitasJwtAuthenticationConverter;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasSecurityProblemHandlers;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Configuration
@EnableWebSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class OrchestrationSecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(OrchestrationSecurityConfig.class);

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
        SanitasSecurityProblemHandlers problemHandlers = new SanitasSecurityProblemHandlers();
        SanitasJwtAuthenticationConverter jwtAuthenticationConverter = new SanitasJwtAuthenticationConverter();
        RequestMatcher assignCarerMatcher = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, "/api/booking-orchestration/assign-carer");

        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers))
                .addFilterAfter(
                        new CarerAssignmentInvitationGuardFilter(jwtDecoder, assignCarerMatcher),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/**",
                                "/api/booking-orchestration/health")
                        .permitAll()
                        .requestMatchers("/actuator/**")
                        .hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/booking-orchestration/assign-carer",
                                "/api/booking-orchestration/remove-carer")
                        .hasAnyRole(
                                SanitasJwtClaims.ROLE_ORG_ADMIN,
                                SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/booking-orchestration/cancel-booking",
                                "/api/booking-orchestration/shift-requests/*/accept",
                                "/api/booking-orchestration/shift-requests/*/decline")
                        .hasAnyRole(
                                SanitasJwtClaims.ROLE_ORG_ADMIN,
                                SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/booking-orchestration/shift-requests",
                                "/api/booking-orchestration/shift-requests/*/withdraw")
                        .hasRole(SanitasJwtClaims.ROLE_CARER)
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)));

        return http.build();
    }

    @Bean
    public OAuth2AuthorizedClientManager authorizedClientManager(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuth2AuthorizedClientService authorizedClientService) {
        OAuth2AuthorizedClientProvider authorizedClientProvider = OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build();

        AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                        clientRegistrationRepository,
                        authorizedClientService);
        authorizedClientManager.setAuthorizedClientProvider(authorizedClientProvider);
        return authorizedClientManager;
    }

    /**
     * Blocks direct {@code ROLE_CARER} self-assignment on {@code POST /api/booking-orchestration/assign-carer}
     * with {@code 403 Forbidden}; carers may only be assigned when forwarded by {@code invitation-service}
     * carrying a valid {@code X-Service-Authorization} M2M JWT with scope {@code internal:invitation-assign}
     * and zero user roles (Phase 2 / Q-09 / ADR-0001).
     */
    static final class CarerAssignmentInvitationGuardFilter extends OncePerRequestFilter {

        private static final String AUTHORITY_ORG_ADMIN = "ROLE_" + SanitasJwtClaims.ROLE_ORG_ADMIN;
        private static final String AUTHORITY_FACILITY_MANAGER = "ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER;
        private static final String AUTHORITY_CARER = "ROLE_" + SanitasJwtClaims.ROLE_CARER;

        private final JwtDecoder jwtDecoder;
        private final RequestMatcher assignCarerMatcher;

        CarerAssignmentInvitationGuardFilter(JwtDecoder jwtDecoder, RequestMatcher assignCarerMatcher) {
            this.jwtDecoder = jwtDecoder;
            this.assignCarerMatcher = assignCarerMatcher;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return !assignCarerMatcher.matches(request);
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
                filterChain.doFilter(request, response);
                return;
            }

            boolean isAdminOrManager = authentication.getAuthorities().stream()
                    .anyMatch(a -> AUTHORITY_ORG_ADMIN.equals(a.getAuthority())
                            || AUTHORITY_FACILITY_MANAGER.equals(a.getAuthority()));
            boolean isCarer = authentication.getAuthorities().stream()
                    .anyMatch(a -> AUTHORITY_CARER.equals(a.getAuthority()));

            if (isCarer && !isAdminOrManager) {
                boolean validInvitationServiceToken = DualJwtServiceAuthorizationFilter.hasValidServiceToken(
                        request, jwtDecoder, SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN);
                if (!validInvitationServiceToken) {
                    log.warn("Rejected direct CARER assignment attempt on {} {} (missing or invalid internal:invitation-assign token)",
                            request.getMethod(), request.getRequestURI());
                    SanitasSecurityProblemHandlers.writeForbidden(
                            request,
                            response,
                            "Carers can only be assigned through an accepted invitation");
                    return;
                }
            }

            filterChain.doFilter(request, response);
        }
    }
}
