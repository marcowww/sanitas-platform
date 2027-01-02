package com.healthcare.staffing.orchestration.client;

import com.healthcare.staffing.orchestration.config.ServiceProperties;
import com.healthcare.staffing.orchestration.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.orchestration.dto.BlockAvailabilityRequest;
import com.healthcare.staffing.orchestration.dto.CarerSummary;
import com.healthcare.staffing.orchestration.dto.UnblockAvailabilityRequest;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.orchestration.security.ServiceTokenProvider;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class CarerServiceClient {

    private static final Logger logger = LoggerFactory.getLogger(CarerServiceClient.class);

    private final WebClient webClient;
    private final ServiceProperties serviceProperties;
    private final ServiceTokenProvider serviceTokenProvider;

    @Autowired
    public CarerServiceClient(
            WebClient.Builder webClientBuilder,
            ServiceProperties serviceProperties,
            ServiceTokenProvider serviceTokenProvider) {
        this.serviceProperties = serviceProperties;
        this.serviceTokenProvider = serviceTokenProvider;
        this.webClient = webClientBuilder
                .baseUrl(serviceProperties.getCarerService().getBaseUrl())
                .build();
    }

    /**
     * Preflight tenancy, existence, and D-17 compliance profile lookup executed before Phase 1 booking
     * so a caller cannot commit BOOKED (or emit BookingBooked) for a missing, cross-organisation,
     * or hard-ineligible carer.
     */
    @CircuitBreaker(name = "carer-service", fallbackMethod = "getCarerFallback")
    @Retry(name = "carer-service")
    public CarerSummary getCarer(UUID carerId) {
        logger.info("Loading carer profile and verifying tenancy with carer service");
        CarerSummary carer;
        try {
            carer = webClient.get()
                    .uri("/api/carers/{carerId}", carerId)
                    .retrieve()
                    .bodyToMono(CarerSummary.class)
                    .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.warn("Carer service rejected preflight carer lookup with HTTP status {}", statusCode);
            String detail = "Carer access check failed: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, reasonCode, e);
            }
            throw new CarerClientException(detail, statusCode, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error loading carer from carer service; exception type: {}",
                    e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }

        if (carer == null) {
            throw new CarerServiceException(
                    "Carer service returned an empty carer profile",
                    HttpStatus.BAD_GATEWAY.value(),
                    null,
                    null);
        }
        return carer;
    }

    /**
     * Loads committed availability blocks for authoritative preflight overlap verification.
     */
    @CircuitBreaker(name = "carer-service", fallbackMethod = "getAvailabilityBlocksFallback")
    @Retry(name = "carer-service")
    public List<AvailabilityBlockSummary> getAvailabilityBlocks(UUID carerId) {
        logger.info("Loading carer availability blocks from carer service");
        try {
            List<AvailabilityBlockSummary> blocks = webClient.get()
                    .uri("/api/carers/{carerId}/availability/blocks", carerId)
                    .retrieve()
                    .bodyToMono(new ParameterizedTypeReference<List<AvailabilityBlockSummary>>() {})
                    .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                    .block();
            return blocks == null ? List.of() : blocks;
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.warn("Carer service failed to load availability blocks with HTTP status {}", statusCode);
            String detail = "Failed to load carer availability blocks: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, reasonCode, e);
            }
            throw new CarerClientException(detail, statusCode, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error loading carer availability blocks; exception type: {}",
                    e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    @CircuitBreaker(name = "carer-service", fallbackMethod = "blockAvailabilityFallback")
    @Retry(name = "carer-service")
    public void blockAvailability(UUID carerId, UUID bookingId, Instant startTime,
                                  Instant endTime, String idempotencyKey) {
        executeBlockAvailability(carerId, bookingId, startTime, endTime, idempotencyKey, null);
    }

    @CircuitBreaker(name = "carer-service", fallbackMethod = "blockAvailabilityWithTokenFallback")
    @Retry(name = "carer-service")
    public void blockAvailability(UUID carerId, UUID bookingId, Instant startTime,
                                  Instant endTime, String idempotencyKey, String blockToken) {
        executeBlockAvailability(carerId, bookingId, startTime, endTime, idempotencyKey, blockToken);
    }

    private void executeBlockAvailability(UUID carerId, UUID bookingId, Instant startTime,
                                          Instant endTime, String idempotencyKey, String blockToken) {
        logger.info("Calling carer service to block availability for bookingId={}", bookingId);

        BlockAvailabilityRequest request = new BlockAvailabilityRequest(bookingId, startTime, endTime, null);
        String serviceJwt = serviceTokenProvider.getOrchestratorToken();

        try {
            webClient.put()
                    .uri("/api/carers/{carerId}/availability/block", carerId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        headers.set(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                        if (idempotencyKey != null) {
                            headers.set(IdempotencyKeys.HEADER_NAME, idempotencyKey);
                        }
                        if (blockToken != null) {
                            headers.set(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, blockToken);
                        }
                    })
                    .bodyValue(request)
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                    .block();

            logger.info("Successfully blocked availability for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Carer service rejected availability block for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to block carer availability: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, reasonCode, e);
            }
            throw new CarerClientException(detail, statusCode, reasonCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling carer service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    /**
     * Releases every availability block held for a booking, using {@code internal:reconcile}.
     * Returns the affected carer IDs; an empty list means nothing was held.
     */
    @Retry(name = "carer-service")
    public List<UUID> releaseBookingBlocks(UUID bookingId) {
        logger.info("Calling carer service to release availability for bookingId={}", bookingId);
        String serviceJwt = serviceTokenProvider.getReconcilerToken();
        try {
            ReleaseResult result = webClient.put()
                    .uri("/api/carers/availability/release")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .bodyValue(new UnblockAvailabilityRequest(bookingId, null))
                    .retrieve()
                    .bodyToMono(ReleaseResult.class)
                    .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                    .block();
            if (result == null || result.releasedCarerIds() == null) {
                throw new CarerServiceException(
                        "Carer service returned an empty release result", HttpStatus.BAD_GATEWAY.value(), null, null);
            }
            return result.releasedCarerIds();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            logger.error("Carer service rejected availability release for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException("Failed to release carer availability", statusCode, null, e);
            }
            throw new CarerClientException("Failed to release carer availability", statusCode, null, e);
        } catch (CarerServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error releasing availability for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    record ReleaseResult(List<UUID> releasedCarerIds) {
    }

    // User-initiated removal unblock path (Dual-JWT, intentionally not gated by forward circuit breaker)
    @Retry(name = "carer-service")
    public void unblockAvailability(UUID carerId, UUID bookingId, String idempotencyKey) {
        executeUnblockAvailability(carerId, bookingId, idempotencyKey, null, false);
    }

    @Retry(name = "carer-service")
    public void unblockAvailability(UUID carerId, UUID bookingId, String idempotencyKey, String blockToken) {
        executeUnblockAvailability(carerId, bookingId, idempotencyKey, blockToken, false);
    }

    // Compensation/reconciliation unblock path (system reconciler M2M credentials: internal:reconcile)
    @Retry(name = "carer-service")
    public void reconcileUnblockAvailability(UUID carerId, UUID bookingId, String idempotencyKey) {
        executeUnblockAvailability(carerId, bookingId, idempotencyKey, null, true);
    }

    @Retry(name = "carer-service")
    public void reconcileUnblockAvailability(UUID carerId, UUID bookingId, String idempotencyKey, String blockToken) {
        executeUnblockAvailability(carerId, bookingId, idempotencyKey, blockToken, true);
    }

    private void executeUnblockAvailability(
            UUID carerId, UUID bookingId, String idempotencyKey, String blockToken, boolean useReconcilerToken) {
        logger.info("Calling carer service to unblock availability for bookingId={}", bookingId);

        UnblockAvailabilityRequest request = new UnblockAvailabilityRequest(bookingId, null);
        String serviceJwt = useReconcilerToken
                ? serviceTokenProvider.getReconcilerToken()
                : serviceTokenProvider.getOrchestratorToken();

        try {
            webClient.put()
                    .uri("/api/carers/{carerId}/availability/unblock", carerId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        if (useReconcilerToken) {
                            headers.set(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                        } else {
                            headers.set(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                        }
                        if (idempotencyKey != null) {
                            headers.set(IdempotencyKeys.HEADER_NAME, idempotencyKey);
                        }
                        if (blockToken != null) {
                            headers.set(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, blockToken);
                        }
                    })
                    .bodyValue(request)
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                    .block();

            logger.info("Successfully unblocked availability for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Carer service rejected availability unblock for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to unblock carer availability: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, reasonCode, e);
            }
            throw new CarerClientException(detail, statusCode, reasonCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling carer service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    public CarerSummary getCarerFallback(UUID carerId, CallNotPermittedException ex) {
        logger.error("Carer service circuit breaker activated during preflight carer lookup");
        throw new CarerServiceException(
                "Carer service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                null,
                ex);
    }

    public List<AvailabilityBlockSummary> getAvailabilityBlocksFallback(UUID carerId, CallNotPermittedException ex) {
        logger.error("Carer service circuit breaker activated during preflight availability block lookup");
        throw new CarerServiceException(
                "Carer service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                null,
                ex);
    }

    public void blockAvailabilityFallback(UUID carerId, UUID bookingId, Instant startTime,
                                          Instant endTime, String idempotencyKey,
                                          CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    public void blockAvailabilityWithTokenFallback(UUID carerId, UUID bookingId, Instant startTime,
                                                   Instant endTime, String idempotencyKey, String blockToken,
                                                   CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    private void throwCircuitBreakerOpen(UUID bookingId, CallNotPermittedException ex) {
        logger.error("Carer service circuit breaker activated for bookingId={}", bookingId);
        throw new CarerServiceException(
                "Carer service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                null,
                ex);
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode >= 500 || statusCode == 408 || statusCode == 429;
    }

    public static class CarerServiceException extends DownstreamServiceException {
        public CarerServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public CarerServiceException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, false, reasonCode, cause);
        }
    }

    public static class RetryableCarerServiceException extends CarerServiceException {
        public RetryableCarerServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public RetryableCarerServiceException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, reasonCode, cause);
        }
    }

    public static class CarerClientException extends CarerServiceException {
        public CarerClientException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public CarerClientException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, reasonCode, cause);
        }
    }
}
