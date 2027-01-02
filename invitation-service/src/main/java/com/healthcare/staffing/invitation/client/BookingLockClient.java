package com.healthcare.staffing.invitation.client;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.invitation.config.InvitationServiceProperties;
import com.healthcare.staffing.invitation.security.InvitationServiceTokenProvider;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Coordinates invitation locks on {@code booking-service} (#80):
 * <ul>
 *   <li>{@link #acquireLock}: Dual-JWT ({@code Authorization} manager JWT forwarded by
 *       {@code InvitationWebClientConfig} + {@code X-Service-Authorization} carrying
 *       {@code internal:invitation-lock})</li>
 *   <li>{@link #backfillLock} and {@link #releaseLock}: M2M-only ({@code Authorization} carrying
 *       {@code internal:invitation-lock}, no user JWT)</li>
 * </ul>
 */
@Component
public class BookingLockClient {

    private static final Logger logger = LoggerFactory.getLogger(BookingLockClient.class);

    private final WebClient webClient;
    private final InvitationServiceProperties properties;
    private final InvitationServiceTokenProvider tokenProvider;

    public BookingLockClient(
            WebClient.Builder webClientBuilder,
            InvitationServiceProperties properties,
            InvitationServiceTokenProvider tokenProvider) {
        this.properties = properties;
        this.tokenProvider = tokenProvider;
        this.webClient = webClientBuilder
                .baseUrl(properties.getBookingService().getBaseUrl())
                .build();
    }

    /**
     * Locks the shift for a newly preparing invitation on behalf of the calling manager.
     *
     * <p>4xx responses are definite refusals ({@code unknownOutcome=false}) preserving downstream
     * {@code reasonCode}. 5xx and transport/timeout failures mark {@code unknownOutcome=true} so
     * the caller preserves the {@code PREPARING} row for idempotent retry or cleanup.
     */
    public void acquireLock(
            UUID invitationId,
            UUID bookingId,
            UUID carerId,
            Instant expiresAt,
            long termsVersion,
            boolean declineWaiting) {
        // Acquire M2M token BEFORE sending any request; auth-server outages fail with 503 (unknownOutcome=false)
        String serviceJwt = tokenProvider.getInvitationLockToken();

        logger.info("Acquiring invitation lock on booking-service for invitationId={} bookingId={}",
                invitationId, bookingId);
        try {
            webClient.put()
                    .uri("/api/invitation-locks/{invitationId}", invitationId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .bodyValue(new LockPayload(bookingId, carerId, expiresAt, termsVersion, declineWaiting))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(properties.getBookingService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);

            if (statusCode >= 400
                    && statusCode < 500
                    && statusCode != HttpStatus.REQUEST_TIMEOUT.value()) {
                logger.warn("Booking service refused invitation lock with HTTP {} (reasonCode={}) for invitationId={} bookingId={}",
                        statusCode, reasonCode, invitationId, bookingId);
                throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
            }

            if (ConflictReasonCodes.TRY_AGAIN_SHORTLY.equals(reasonCode)) {
                // The shift's row was busy for too long: this call wrote nothing, so pass that on as it is
                logger.warn("Booking service was busy (HTTP {}) while acquiring invitation lock for invitationId={} bookingId={}",
                        statusCode, invitationId, bookingId);
                throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
            }

            logger.error("Booking service failed with HTTP {} while acquiring invitation lock for invitationId={} bookingId={}; outcome is uncertain",
                    statusCode, invitationId, bookingId);
            throw new DownstreamServiceException(
                    "Invitation lock outcome is unknown after booking-service failure. Please retry with the same Idempotency-Key or verify shift state.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    reasonCode,
                    e);
        } catch (DownstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling booking-service lock endpoint for invitationId={} bookingId={}; exception type: {}",
                    invitationId, bookingId, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Invitation lock outcome is unknown after booking-service communication failure. Please retry with the same Idempotency-Key or verify shift state.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    null,
                    e);
        }
    }

    /**
     * Backfills a lock for a pre-existing {@code PENDING} invitation using M2M-only auth
     * ({@code termsVersion = null}, {@code declineWaiting = false}).
     */
    public void backfillLock(UUID invitationId, UUID bookingId, UUID carerId, Instant expiresAt) {
        String serviceJwt = tokenProvider.getInvitationLockToken();

        logger.info("Backfilling invitation lock on booking-service for invitationId={} bookingId={}",
                invitationId, bookingId);
        try {
            webClient.put()
                    .uri("/api/invitation-locks/{invitationId}", invitationId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .bodyValue(new LockPayload(bookingId, carerId, expiresAt, null, false))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(properties.getBookingService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            logger.warn("Booking service returned HTTP {} (reasonCode={}) during lock backfill for invitationId={} bookingId={}",
                    statusCode, reasonCode, invitationId, bookingId);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (DownstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error backfilling invitation lock for invitationId={} bookingId={}; exception type: {}",
                    invitationId, bookingId, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Booking service is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }

    /**
     * Releases an invitation lock (or leaves a release tombstone if no lock exists yet) using
     * M2M-only auth ({@code internal:invitation-lock}). Idempotent.
     */
    public void releaseLock(UUID invitationId, UUID bookingId, UUID carerId) {
        String serviceJwt = tokenProvider.getInvitationLockToken();

        logger.info("Releasing invitation lock on booking-service for invitationId={} bookingId={}",
                invitationId, bookingId);
        try {
            webClient.post()
                    .uri("/api/invitation-locks/{invitationId}/release", invitationId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .bodyValue(new ReleasePayload(bookingId, carerId))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(properties.getBookingService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            logger.warn("Booking service returned HTTP {} (reasonCode={}) during lock release for invitationId={} bookingId={}",
                    statusCode, reasonCode, invitationId, bookingId);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (DownstreamServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error releasing invitation lock for invitationId={} bookingId={}; exception type: {}",
                    invitationId, bookingId, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Booking service is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record LockPayload(
            UUID bookingId,
            UUID carerId,
            Instant expiresAt,
            Long termsVersion,
            Boolean declineWaiting
    ) {
    }

    private record ReleasePayload(UUID bookingId, UUID carerId) {
    }
}
