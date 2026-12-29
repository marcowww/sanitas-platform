package com.healthcare.staffing.invitation.config;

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
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class InvitationSecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        SanitasSecurityProblemHandlers problemHandlers = new SanitasSecurityProblemHandlers();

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
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(HttpMethod.POST, "/api/invitations")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.POST, "/api/invitations/*/withdraw")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.GET, "/api/invitations/shift/**")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.POST, "/api/invitations/*/respond")
                                .hasRole(SanitasJwtClaims.ROLE_CARER)
                        .requestMatchers(HttpMethod.GET, "/api/invitations/**")
                                .hasAnyRole(
                                        SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        SanitasJwtClaims.ROLE_CARER)
                        .anyRequest().authenticated());

        return http.build();
    }
}
