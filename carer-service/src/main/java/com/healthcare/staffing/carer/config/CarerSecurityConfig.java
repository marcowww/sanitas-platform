package com.healthcare.staffing.carer.config;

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

@Configuration
@EnableWebSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CarerSecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder) throws Exception {
        SanitasSecurityProblemHandlers problemHandlers = new SanitasSecurityProblemHandlers();
        PathPatternRequestMatcher.Builder mvc = PathPatternRequestMatcher.withDefaults();
        RequestMatcher internalAvailabilityMatcher = new OrRequestMatcher(
                mvc.matcher(HttpMethod.PUT, "/api/carers/*/availability/block"),
                mvc.matcher(HttpMethod.PUT, "/api/carers/*/availability/unblock"),
                mvc.matcher(HttpMethod.PUT, "/api/carers/availability/release"));

        http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(problemHandlers)
                        .accessDeniedHandler(problemHandlers)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(new SanitasJwtAuthenticationConverter())))
                .addFilterAfter(
                        new DualJwtServiceAuthorizationFilter(jwtDecoder, internalAvailabilityMatcher),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(HttpMethod.POST, "/api/carers")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.GET, "/api/carers")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.PUT, "/api/carers/*/status")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.DELETE, "/api/carers/*")
                                .hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(HttpMethod.PUT, "/api/carers/availability/release")
                                .hasAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(internalAvailabilityMatcher)
                                .hasAnyAuthority(
                                        "ROLE_" + SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        "ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        "ROLE_" + SanitasJwtClaims.ROLE_CARER,
                                        SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE)
                        .requestMatchers(HttpMethod.GET, "/api/carers/**")
                                .hasAnyRole(
                                        SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(HttpMethod.PUT, "/api/carers/*")
                                .hasAnyRole(
                                        SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        SanitasJwtClaims.ROLE_CARER)
                        .anyRequest().authenticated());

        return http.build();
    }
}
