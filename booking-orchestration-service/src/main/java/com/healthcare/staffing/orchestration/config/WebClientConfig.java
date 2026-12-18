package com.healthcare.staffing.orchestration.config;

import com.healthcare.staffing.orchestration.security.ServiceTokenProvider;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class WebClientConfig {

    @Bean
    public WebClient.Builder webClientBuilder(ServiceTokenProvider serviceTokenProvider) {
        return WebClient.builder()
                .filter((request, next) -> {
                    String correlationId = CorrelationIds.currentOrGenerate();
                    String userJwt = extractCurrentUserJwt();
                    String serviceJwt = serviceTokenProvider.getOrchestratorToken();

                    ClientRequest enrichedRequest = ClientRequest.from(request)
                            .headers(headers -> {
                                headers.set(CorrelationIds.HEADER_NAME, correlationId);
                                if (userJwt != null) {
                                    headers.set(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + userJwt);
                                }
                                headers.set(
                                        SanitasJwtClaims.SERVICE_AUTH_HEADER,
                                        SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                            })
                            .build();

                    return next.exchange(enrichedRequest);
                });
    }

    private static String extractCurrentUserJwt() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuthenticationToken
                && jwtAuthenticationToken.getToken() != null) {
            String tokenValue = jwtAuthenticationToken.getToken().getTokenValue();
            if (tokenValue != null && !tokenValue.isBlank()) {
                return tokenValue;
            }
        }
        return null;
    }
}
