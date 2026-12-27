package com.healthcare.staffing.orchestration.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.stereotype.Component;

/**
 * Acquires and caches the orchestrator and reconciler M2M access tokens via Spring Security's
 * {@link OAuth2AuthorizedClientManager} ({@code client_credentials} grant).
 */
@Component
public class OAuth2ServiceTokenProvider implements ServiceTokenProvider {

    public static final String CLIENT_REGISTRATION_ID = "orchestrator-m2m";
    public static final String PRINCIPAL_NAME = "booking-orchestration-service";

    public static final String RECONCILER_CLIENT_REGISTRATION_ID = "reconciler-m2m";
    public static final String RECONCILER_PRINCIPAL_NAME = "booking-orchestration-reconciler";

    private static final Logger logger = LoggerFactory.getLogger(OAuth2ServiceTokenProvider.class);

    private final OAuth2AuthorizedClientManager authorizedClientManager;

    public OAuth2ServiceTokenProvider(OAuth2AuthorizedClientManager authorizedClientManager) {
        this.authorizedClientManager = authorizedClientManager;
    }

    @Override
    public String getOrchestratorToken() {
        return acquireToken(CLIENT_REGISTRATION_ID, PRINCIPAL_NAME, "orchestrator");
    }

    @Override
    public String getReconcilerToken() {
        return acquireToken(RECONCILER_CLIENT_REGISTRATION_ID, RECONCILER_PRINCIPAL_NAME, "reconciler");
    }

    private String acquireToken(String registrationId, String principalName, String tokenRole) {
        OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                .withClientRegistrationId(registrationId)
                .principal(principalName)
                .build();

        OAuth2AuthorizedClient authorizedClient;
        try {
            authorizedClient = authorizedClientManager.authorize(authorizeRequest);
        } catch (RuntimeException e) {
            logger.error("Failed to acquire {} service access token (exception type: {})",
                    tokenRole, e.getClass().getSimpleName());
            throw new ServiceTokenAcquisitionException("Service authentication provider is currently unavailable", e);
        }

        if (authorizedClient == null
                || authorizedClient.getAccessToken() == null
                || authorizedClient.getAccessToken().getTokenValue() == null
                || authorizedClient.getAccessToken().getTokenValue().isBlank()) {
            logger.error("Failed to acquire {} service access token (empty token response)", tokenRole);
            throw new ServiceTokenAcquisitionException("Service authentication provider is currently unavailable", null);
        }

        return authorizedClient.getAccessToken().getTokenValue();
    }
}
