package com.healthcare.staffing.readapi.config;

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
public class ReadApiSecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        SanitasSecurityProblemHandlers problemHandlers = new SanitasSecurityProblemHandlers();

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
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/api/read/health")
                                .permitAll()
                        .requestMatchers("/actuator/**").hasRole(SanitasJwtClaims.ROLE_ORG_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/api/read/shift/**")
                                .hasAnyRole(SanitasJwtClaims.ROLE_ORG_ADMIN, SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                        .requestMatchers(HttpMethod.GET, "/api/read/carer/**")
                                .hasAnyRole(
                                        SanitasJwtClaims.ROLE_ORG_ADMIN,
                                        SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                                        SanitasJwtClaims.ROLE_CARER)
                        .anyRequest().authenticated());

        return http.build();
    }
}
