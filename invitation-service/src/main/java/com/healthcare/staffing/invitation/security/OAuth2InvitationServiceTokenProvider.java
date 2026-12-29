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
 * Acquires and caches the {@code invitation-assign-m2m} ({@code internal:invitation-assign})
 * access token via Spring Security's {@link OAuth2AuthorizedClientManager}.
 */
@Component
public class OAuth2InvitationServiceTokenProvider implements InvitationServiceTokenProvider {

    public static final String CLIENT_REGISTRATION_ID = "invitation-assign-m2m";
    public static final String PRINCIPAL_NAME = "invitation-service";

    private static final Logger logger = LoggerFactory.getLogger(OAuth2InvitationServiceTokenProvider.class);

    private final OAuth2AuthorizedClientManager authorizedClientManager;

    public OAuth2InvitationServiceTokenProvider(OAuth2AuthorizedClientManager authorizedClientManager) {
        this.authorizedClientManager = authorizedClientManager;
    }

    @Override
    public String getInvitationAssignToken() {
        OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                .withClientRegistrationId(CLIENT_REGISTRATION_ID)
                .principal(PRINCIPAL_NAME)
                .build();

        OAuth2AuthorizedClient authorizedClient;
        try {
            authorizedClient = authorizedClientManager.authorize(authorizeRequest);
        } catch (RuntimeException e) {
            logger.error("Failed to acquire invitation-assign service access token (exception type: {})",
                    e.getClass().getSimpleName());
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
            logger.error("Failed to acquire invitation-assign service access token (empty token response)");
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
