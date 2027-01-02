package com.healthcare.staffing.invitation.security;

import com.healthcare.staffing.shared.error.DownstreamServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.stereotype.Component;

/**
 * Acquires and caches OAuth2 client-credentials service access tokens for {@code invitation-service}
 * via Spring Security's {@link OAuth2AuthorizedClientManager}.
 */
@Component
public class OAuth2InvitationServiceTokenProvider implements InvitationServiceTokenProvider {

    public static final String CLIENT_REGISTRATION_ID = "invitation-assign-m2m";
    public static final String LOCK_CLIENT_REGISTRATION_ID = "invitation-lock-m2m";
    public static final String PRINCIPAL_NAME = "invitation-service";

    private static final Logger logger = LoggerFactory.getLogger(OAuth2InvitationServiceTokenProvider.class);

    private final OAuth2AuthorizedClientManager authorizedClientManager;

    public OAuth2InvitationServiceTokenProvider(OAuth2AuthorizedClientManager authorizedClientManager) {
        this.authorizedClientManager = authorizedClientManager;
    }

    @Override
    public String getInvitationAssignToken() {
        return authorizeToken(CLIENT_REGISTRATION_ID, "invitation-assign");
    }

    @Override
    public String getInvitationLockToken() {
        return authorizeToken(LOCK_CLIENT_REGISTRATION_ID, "invitation-lock");
    }

    private String authorizeToken(String registrationId, String label) {
        OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                .withClientRegistrationId(registrationId)
                .principal(PRINCIPAL_NAME)
                .build();

        OAuth2AuthorizedClient authorizedClient;
        try {
            authorizedClient = authorizedClientManager.authorize(authorizeRequest);
        } catch (RuntimeException e) {
            logger.error("Failed to acquire {} service access token (exception type: {})",
                    label, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Service authentication provider is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    false,
                    null,
                    e);
        }

        if (authorizedClient == null
                || authorizedClient.getAccessToken() == null
                || authorizedClient.getAccessToken().getTokenValue() == null
                || authorizedClient.getAccessToken().getTokenValue().isBlank()) {
            logger.error("Failed to acquire {} service access token (empty token response)", label);
            throw new DownstreamServiceException(
                    "Service authentication provider is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    false,
                    null,
                    null);
        }

        return authorizedClient.getAccessToken().getTokenValue();
    }
}
