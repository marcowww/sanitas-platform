package com.healthcare.staffing.booking.config;

import com.healthcare.staffing.shared.security.DualJwtServiceAuthorizationFilter;
import com.healthcare.staffing.shared.security.SanitasJwtAuthenticationConverter;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasSecurityProblemHandlers;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.Set;

@Configuration
@EnableWebSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class BookingSecurityConfig {

    private static final String AUTHORITY_ORG_ADMIN = "ROLE_" + SanitasJwtClaims.ROLE_ORG_ADMIN;
    private static final String AUTHORITY_FACILITY_MANAGER = "ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER;
    private static final String AUTHORITY_CARER = "ROLE_" + SanitasJwtClaims.ROLE_CARER;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
        SanitasSecurityProblemHandlers problemHandlers = new SanitasSecurityProblemHandlers();
        PathPatternRequestMatcher.Builder mvc = PathPatternRequestMatcher.withDefaults();
        RequestMatcher internalCoordinationMatcher = new OrRequestMatcher(
                mvc.matcher(HttpMethod.POST, "/api/bookings/*/book"),
                mvc.matcher(HttpMethod.POST, "/api/bookings/*/pullout"),
                mvc.matcher(HttpMethod.POST, "/api/shift-requests/*/released"));
        // Steps of a shift request: always a user's own action, run by the orchestrator
        RequestMatcher carerStepMatcher = new OrRequestMatcher(
                mvc.matcher(HttpMethod.POST, "/api/shift-requests"),
                mvc.matcher(HttpMethod.POST, "/api/shift-requests/*/reserve"));
        RequestMatcher managerStepMatcher = new OrRequestMatcher(
                mvc.matcher(HttpMethod.POST, "/api/shift-requests/*/choose"),
                mvc.matcher(HttpMethod.POST, "/api/shift-requests/*/confirm"));
        RequestMatcher endRequestMatcher = mvc.matcher(HttpMethod.POST, "/api/shift-requests/*/end");
        RequestMatcher requestStepMatcher =
                new OrRequestMatcher(carerStepMatcher, managerStepMatcher, endRequestMatcher);
        RequestMatcher invitationLockMatcher = mvc.matcher(HttpMethod.PUT, "/api/invitation-locks/*");

        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(new SanitasJwtAuthenticationConverter()))
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers))
                .addFilterAfter(
                        new DualJwtServiceAuthorizationFilter(jwtDecoder, internalCoordinationMatcher),
                        BearerTokenAuthenticationFilter.class)
                // These filters must never match the same request: each request is only filtered once
                .addFilterAfter(
                        new DualJwtServiceAuthorizationFilter(jwtDecoder, requestStepMatcher,
                                SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE, Set.of()),
                        BearerTokenAuthenticationFilter.class)
                .addFilterAfter(
                        new DualJwtServiceAuthorizationFilter(jwtDecoder, invitationLockMatcher,
                                SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK,
                                Set.of(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK)),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(HttpMethod.POST, "/api/bookings")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.PUT, "/api/bookings/**")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.POST, "/api/bookings/*/cancel", "/api/bookings/*/complete")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.POST, "/api/bookings/*/worked-hours")
                                .hasAnyRole(
                                        SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(internalCoordinationMatcher)
                                .hasAnyAuthority(
                                        AUTHORITY_ORG_ADMIN,
                                        AUTHORITY_FACILITY_MANAGER,
                                        AUTHORITY_CARER,
                                        SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(HttpMethod.GET, "/api/bookings")
                                .hasAnyAuthority(
                                        AUTHORITY_ORG_ADMIN,
                                        AUTHORITY_FACILITY_MANAGER,
                                        AUTHORITY_CARER)
                        .requestMatchers(HttpMethod.GET, "/api/bookings/**")
                                .hasAnyAuthority(
                                        AUTHORITY_ORG_ADMIN,
                                        AUTHORITY_FACILITY_MANAGER,
                                        AUTHORITY_CARER,
                                        SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(carerStepMatcher).hasRole(SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(managerStepMatcher)
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(endRequestMatcher)
                                .hasAnyAuthority(AUTHORITY_ORG_ADMIN, AUTHORITY_FACILITY_MANAGER, AUTHORITY_CARER)
                        .requestMatchers(HttpMethod.GET, "/api/shift-requests/unfinished")
                                .hasAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(HttpMethod.POST, "/api/shift-requests/*/repair")
                                .hasAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(HttpMethod.GET, "/api/shift-requests/options")
                                .hasRole(SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(HttpMethod.GET, "/api/shift-requests", "/api/shift-requests/*")
                                .hasAnyAuthority(AUTHORITY_ORG_ADMIN, AUTHORITY_FACILITY_MANAGER, AUTHORITY_CARER)
                        .requestMatchers(invitationLockMatcher)
                                .hasAnyAuthority(
                                        AUTHORITY_ORG_ADMIN,
                                        AUTHORITY_FACILITY_MANAGER,
                                        SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK)
                        .requestMatchers(HttpMethod.POST, "/api/invitation-locks/*/release")
                                .hasAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_INVITATION_LOCK)
                        .requestMatchers("/api/shift-settings")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers("/api/shift-requests/**", "/api/invitation-locks/**", "/api/shift-settings/**")
                                .denyAll()
                        .anyRequest().authenticated());

        return http.build();
    }
}
