package com.healthcare.staffing.invitation.client;

import com.healthcare.staffing.invitation.config.InvitationServiceProperties;
import com.healthcare.staffing.invitation.security.InvitationServiceTokenProvider;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;

/**
 * Delegates accepted-invitation shift assignment to {@code booking-orchestration-service} using
 * Dual-JWT authentication: the carer's {@code Authorization} Bearer JWT (forwarded by
 * {@code InvitationWebClientConfig}) plus an {@code X-Service-Authorization} M2M JWT carrying
 * {@code internal:invitation-assign} (ADR-0001 / PF-14 / #40).
 */
@Component
public class OrchestrationClient {

    private static final Logger logger = LoggerFactory.getLogger(OrchestrationClient.class);
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private final WebClient webClient;
    private final InvitationServiceProperties properties;
    private final InvitationServiceTokenProvider tokenProvider;

    public OrchestrationClient(
            WebClient.Builder webClientBuilder,
            InvitationServiceProperties properties,
            InvitationServiceTokenProvider tokenProvider) {
        this.properties = properties;
        this.tokenProvider = tokenProvider;
        this.webClient = webClientBuilder
                .baseUrl(properties.getOrchestrationService().getBaseUrl())
                .build();
    }

    public void assignCarer(UUID bookingId, UUID carerId, String idempotencyKey) {
        // Acquire M2M token BEFORE sending any request; auth-server outages fail fast with 503 (not UNKNOWN)
        String serviceJwt = tokenProvider.getInvitationAssignToken();

        logger.info("Delegating invitation acceptance assignment to orchestration-service for bookingId={}", bookingId);
        try {
            webClient.post()
                    .uri("/api/booking-orchestration/assign-carer")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .header(IdempotencyKeys.HEADER_NAME, idempotencyKey)
                    .bodyValue(new AssignCarerPayload(bookingId, carerId))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(properties.getOrchestrationService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            boolean unknownOutcome = isUnknownOutcomePayload(body);

            if (unknownOutcome) {
                logger.error("Orchestration service reported UNKNOWN outcome for bookingId={} (HTTP {})",
                        bookingId, statusCode);
                throw new DownstreamServiceException(
                        detail,
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        true,
                        reasonCode,
                        e);
            }
            if (statusCode >= 500 && statusCode != HttpStatus.SERVICE_UNAVAILABLE.value()) {
                logger.error("Orchestration service failed with HTTP {} for bookingId={}; outcome is uncertain",
                        statusCode, bookingId);
                throw new DownstreamServiceException(
                        "Shift assignment outcome is unknown after orchestration failure. Please verify shift status or retry with the same Idempotency-Key.",
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        true,
                        reasonCode,
                        e);
            }
            logger.warn("Orchestration service returned HTTP {} (reasonCode={}) for bookingId={}",
                    statusCode, reasonCode, bookingId);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (DownstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            // Timeout or transport error after request dispatch: assignment may have committed downstream
            logger.error("Error calling orchestration-service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Shift assignment outcome is unknown after orchestration communication failure. Please verify shift status or retry with the same Idempotency-Key.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    null,
                    e);
        }
    }

    private static boolean isUnknownOutcomePayload(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        try {
            JsonNode root = JSON_MAPPER.readTree(body);
            JsonNode outcome = root.get("outcome");
            return outcome != null && "UNKNOWN".equalsIgnoreCase(outcome.asString(""));
        } catch (Exception ignored) {
            return false;
        }
    }

    private record AssignCarerPayload(UUID bookingId, UUID carerId) {
    }
}
