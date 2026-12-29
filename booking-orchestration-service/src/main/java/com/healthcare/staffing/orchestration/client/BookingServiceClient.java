package com.healthcare.staffing.orchestration.client;

import com.healthcare.staffing.orchestration.config.ServiceProperties;
import com.healthcare.staffing.orchestration.dto.BookCarerRequest;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.dto.CancelBookingRequest;
import com.healthcare.staffing.orchestration.dto.PulloutCarerRequest;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.util.UUID;

@Component
public class BookingServiceClient {

    private static final Logger logger = LoggerFactory.getLogger(BookingServiceClient.class);

    private final WebClient webClient;
    private final ServiceProperties serviceProperties;
    private final ServiceTokenProvider serviceTokenProvider;

    @Autowired
    public BookingServiceClient(
            WebClient.Builder webClientBuilder,
            ServiceProperties serviceProperties,
            ServiceTokenProvider serviceTokenProvider) {
        this.serviceProperties = serviceProperties;
        this.serviceTokenProvider = serviceTokenProvider;
        this.webClient = webClientBuilder
                .baseUrl(serviceProperties.getBookingService().getBaseUrl())
                .build();
    }

    @CircuitBreaker(name = "booking-service", fallbackMethod = "bookCarerFallback")
    @Retry(name = "booking-service")
    public void bookCarer(UUID bookingId, UUID carerId, String idempotencyKey) {
        executeBookCarer(bookingId, carerId, idempotencyKey, false);
    }

    /**
     * System-credential rollback path (e.g. rolling back a failed carer removal) authenticated
     * strictly with {@code internal:reconcile} so an expired user JWT cannot block compensation.
     */
    @Retry(name = "booking-service")
    public void reconcileBookCarer(UUID bookingId, UUID carerId, String idempotencyKey) {
        executeBookCarer(bookingId, carerId, idempotencyKey, true);
    }

    private void executeBookCarer(UUID bookingId, UUID carerId, String idempotencyKey, boolean useReconcilerToken) {
        logger.info("Calling booking service to book carer for bookingId={}", bookingId);

        BookCarerRequest request = new BookCarerRequest(carerId, null);
        String serviceJwt = useReconcilerToken
                ? serviceTokenProvider.getReconcilerToken()
                : serviceTokenProvider.getOrchestratorToken();

        try {
            webClient.post()
                    .uri("/api/bookings/{bookingId}/book", bookingId)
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
                    })
                    .bodyValue(request)
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();

            logger.info("Successfully booked carer for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Booking service rejected carer assignment for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to book carer: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableBookingServiceException(detail, statusCode, reasonCode, e);
            }
            throw new BookingClientException(detail, statusCode, reasonCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling booking service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    // Authoritative booking read: intentionally NOT gated by the forward 'booking-service'
    // circuit breaker because a freshly-opened breaker must not short-circuit fetching shift
    // times for a booking that just transitioned to BOOKED.
    @Retry(name = "booking-service")
    public BookingSummary getBooking(UUID bookingId) {
        return executeGetBooking(bookingId, false);
    }

    /**
     * Reads a booking with {@code internal:reconcile} instead of the caller's token. The caller of this
     * method must check the result against the user's tenancy.
     */
    @Retry(name = "booking-service")
    public BookingSummary getBookingAsReconciler(UUID bookingId) {
        return executeGetBooking(bookingId, true);
    }

    private BookingSummary executeGetBooking(UUID bookingId, boolean useReconcilerToken) {
        logger.info("Calling booking service to load authoritative shift details for bookingId={}", bookingId);

        String serviceJwt = useReconcilerToken
                ? serviceTokenProvider.getReconcilerToken()
                : serviceTokenProvider.getOrchestratorToken();
        BookingSummary booking;
        try {
            booking = webClient.get()
                    .uri("/api/bookings/{bookingId}", bookingId)
                    .header(useReconcilerToken ? HttpHeaders.AUTHORIZATION : SanitasJwtClaims.SERVICE_AUTH_HEADER,
                            SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .retrieve()
                    .bodyToMono(BookingSummary.class)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Booking service failed to load booking for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to load booking: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableBookingServiceException(detail, statusCode, reasonCode, e);
            }
            throw new BookingClientException(detail, statusCode, reasonCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error loading booking from booking service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }

        if (booking == null
                || booking.startTime() == null
                || booking.endTime() == null
                || !booking.endTime().isAfter(booking.startTime())) {
            logger.error("Booking service returned invalid shift time range for bookingId={}", bookingId);
            throw new BookingServiceException(
                    "Booking service returned invalid shift time range",
                    HttpStatus.BAD_GATEWAY.value(),
                    null,
                    null);
        }

        return booking;
    }

    /**
     * Cancels a booking in {@code booking-service} using the caller's forwarded user JWT.
     * Intentionally not auto-retried on uncertain {@code 5xx}/timeout failures because
     * {@code POST /api/bookings/{id}/cancel} is not idempotency-keyed.
     */
    @CircuitBreaker(name = "booking-service", fallbackMethod = "cancelBookingFallback")
    public void cancelBooking(UUID bookingId, String cancellationReason) {
        logger.info("Calling booking service to cancel bookingId={}", bookingId);

        try {
            webClient.post()
                    .uri("/api/bookings/{bookingId}/cancel", bookingId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(new CancelBookingRequest(cancellationReason))
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();

            logger.info("Successfully cancelled bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Booking service rejected cancellation for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to cancel booking: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableBookingServiceException(detail, statusCode, reasonCode, e);
            }
            throw new BookingClientException(detail, statusCode, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error cancelling booking for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    // User-initiated pullout path (Dual-JWT)
    @Retry(name = "booking-service")
    public void pulloutCarer(UUID bookingId, UUID carerId, String reason,
                             String idempotencyKey, String expectedAssignmentToken) {
        executePulloutCarer(bookingId, carerId, reason, idempotencyKey, expectedAssignmentToken, false);
    }

    // Compensation/reconciliation pullout path: uses system reconciler M2M credentials (internal:reconcile)
    // and intentionally bypasses the forward 'booking-service' circuit breaker.
    @Retry(name = "booking-service")
    public void reconcilePulloutCarer(UUID bookingId, UUID carerId, String reason,
                                      String idempotencyKey, String expectedAssignmentToken) {
        executePulloutCarer(bookingId, carerId, reason, idempotencyKey, expectedAssignmentToken, true);
    }

    private void executePulloutCarer(UUID bookingId, UUID carerId, String reason,
                                     String idempotencyKey, String expectedAssignmentToken,
                                     boolean useReconcilerToken) {
        logger.info("Calling booking service to pull out carer for bookingId={}", bookingId);

        PulloutCarerRequest request = new PulloutCarerRequest(carerId, reason, null);
        String serviceJwt = useReconcilerToken
                ? serviceTokenProvider.getReconcilerToken()
                : serviceTokenProvider.getOrchestratorToken();

        try {
            webClient.post()
                    .uri("/api/bookings/{bookingId}/pullout", bookingId)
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
                        if (expectedAssignmentToken != null) {
                            headers.set(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, expectedAssignmentToken);
                        }
                    })
                    .bodyValue(request)
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();

            logger.info("Successfully pulled out carer for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
            logger.error("Booking service rejected carer pullout for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            String detail = "Failed to pullout carer: " + ApiProblemDetails.extractDownstreamDetail(
                    responseBody, statusCode);
            if (isRetryableStatus(statusCode)) {
                throw new RetryableBookingServiceException(detail, statusCode, reasonCode, e);
            }
            throw new BookingClientException(detail, statusCode, reasonCode, e);
        } catch (ServiceTokenAcquisitionException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error calling booking service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null,
                    e);
        }
    }

    public void bookCarerFallback(UUID bookingId, UUID carerId, String idempotencyKey, CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    public void cancelBookingFallback(UUID bookingId, String cancellationReason, CallNotPermittedException ex) {
        throwCircuitBreakerOpen(bookingId, ex);
    }

    private void throwCircuitBreakerOpen(UUID bookingId, CallNotPermittedException ex) {
        logger.error("Booking service circuit breaker activated for bookingId={}", bookingId);
        throw new BookingServiceException(
                "Booking service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                null,
                ex);
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode >= 500 || statusCode == 408 || statusCode == 429;
    }

    public static class BookingServiceException extends DownstreamServiceException {
        public BookingServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public BookingServiceException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, false, reasonCode, cause);
        }
    }

    public static class RetryableBookingServiceException extends BookingServiceException {
        public RetryableBookingServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public RetryableBookingServiceException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, reasonCode, cause);
        }
    }

    public static class BookingClientException extends BookingServiceException {
        public BookingClientException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public BookingClientException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, reasonCode, cause);
        }
    }
}
