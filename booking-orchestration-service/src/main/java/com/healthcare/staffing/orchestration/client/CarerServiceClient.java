package com.healthcare.staffing.orchestration.client;

import com.healthcare.staffing.orchestration.config.ServiceProperties;
import com.healthcare.staffing.orchestration.dto.BlockAvailabilityRequest;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.LocalDateTime;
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
    
    @CircuitBreaker(name = "carer-service", fallbackMethod = "blockAvailabilityFallback")
    @Retry(name = "carer-service")
    public void blockAvailability(UUID carerId, UUID bookingId, LocalDateTime startTime,
                                  LocalDateTime endTime, String blockedBy) {
        executeBlockAvailability(carerId, bookingId, startTime, endTime, blockedBy, null);
    }

    @CircuitBreaker(name = "carer-service", fallbackMethod = "blockAvailabilityFallback")
    @Retry(name = "carer-service")
    public void blockAvailability(UUID carerId, UUID bookingId, LocalDateTime startTime,
                                  LocalDateTime endTime, String blockedBy, String idempotencyKey) {
        executeBlockAvailability(carerId, bookingId, startTime, endTime, blockedBy, idempotencyKey);
    }

    private void executeBlockAvailability(UUID carerId, UUID bookingId, LocalDateTime startTime,
                                          LocalDateTime endTime, String blockedBy, String idempotencyKey) {
        logger.info("Calling carer service to block availability for bookingId={}", bookingId);

        BlockAvailabilityRequest request = new BlockAvailabilityRequest(bookingId, startTime, endTime, blockedBy);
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
                })
                .bodyValue(request)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(serviceProperties.getCarerService().getTimeout()))
                .block();

            logger.info("Successfully blocked availability for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            logger.error("Carer service rejected availability block for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to block carer availability: " + ApiProblemDetails.extractDownstreamDetail(
                    e.getResponseBodyAsString(), statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, e);
            }
            throw new CarerClientException(detail, statusCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling carer service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }

    // Compensation/unblock path: intentionally NOT gated by the forward 'carer-service' circuit breaker
    // so prior availability failures cannot block releasing a carer's slot.
    @Retry(name = "carer-service")
    public void unblockAvailability(UUID carerId, UUID bookingId, String unblockedBy) {
        executeUnblockAvailability(carerId, bookingId, unblockedBy, null);
    }

    @Retry(name = "carer-service")
    public void unblockAvailability(UUID carerId, UUID bookingId, String unblockedBy, String idempotencyKey) {
        executeUnblockAvailability(carerId, bookingId, unblockedBy, idempotencyKey);
    }

    private void executeUnblockAvailability(UUID carerId, UUID bookingId, String unblockedBy, String idempotencyKey) {
        logger.info("Calling carer service to unblock availability for bookingId={}", bookingId);

        UnblockAvailabilityRequest request = new UnblockAvailabilityRequest(bookingId, unblockedBy);
        String serviceJwt = serviceTokenProvider.getOrchestratorToken();

        try {
            webClient.put()
                .uri("/api/carers/{carerId}/availability/unblock", carerId)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    headers.set(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                    if (idempotencyKey != null) {
                        headers.set(IdempotencyKeys.HEADER_NAME, idempotencyKey);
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
            logger.error("Carer service rejected availability unblock for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to unblock carer availability: " + ApiProblemDetails.extractDownstreamDetail(
                    e.getResponseBodyAsString(), statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableCarerServiceException(detail, statusCode, e);
            }
            throw new CarerClientException(detail, statusCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling carer service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableCarerServiceException(
                    "Carer service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }

    // Fallback methods (narrowed to CallNotPermittedException so downstream errors propagate intact
    // and open-CB failures throw base CarerServiceException without triggering @Retry)
    public void blockAvailabilityFallback(UUID carerId, UUID bookingId, LocalDateTime startTime,
                                          LocalDateTime endTime, String blockedBy, CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    public void blockAvailabilityFallback(UUID carerId, UUID bookingId, LocalDateTime startTime,
                                          LocalDateTime endTime, String blockedBy, String idempotencyKey,
                                          CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    private void throwCircuitBreakerOpen(UUID bookingId, CallNotPermittedException ex) {
        logger.error("Carer service circuit breaker activated for bookingId={}", bookingId);
        throw new CarerServiceException(
                "Carer service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                ex);
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode >= 500 || statusCode == 408 || statusCode == 429;
    }

    public static class CarerServiceException extends DownstreamServiceException {
        public CarerServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }
    }

    public static class RetryableCarerServiceException extends CarerServiceException {
        public RetryableCarerServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }
    }

    public static class CarerClientException extends CarerServiceException {
        public CarerClientException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }
    }
}
