package com.healthcare.staffing.orchestration.client;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.BookingClientException;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.BookingServiceException;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.RetryableBookingServiceException;
import com.healthcare.staffing.orchestration.config.ServiceProperties;
import com.healthcare.staffing.orchestration.dto.ShiftRequestTicketSummary;
import com.healthcare.staffing.orchestration.dto.ShiftRequestView;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.orchestration.security.ServiceTokenProvider;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.util.UUID;

/**
 * Calls {@code booking-service}'s {@code /api/shift-requests/**} endpoints (#80):
 * <ul>
 *   <li>User-initiated steps use Dual-JWT (caller {@code Authorization} forwarded by
 *       {@code WebClientConfig} + {@code X-Service-Authorization: Bearer <internal:orchestrate>}).</li>
 *   <li>Repair-job endpoints ({@code /unfinished}, {@code /repair}, reconciler {@code /released})
 *       use M2M-only {@code Authorization: Bearer <internal:reconcile>}.</li>
 * </ul>
 */
@Component
public class ShiftRequestClient {

    private static final Logger logger = LoggerFactory.getLogger(ShiftRequestClient.class);

    private static final ParameterizedTypeReference<PageResponse<ShiftRequestTicketSummary>> TICKET_PAGE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final WebClient webClient;
    private final ServiceProperties serviceProperties;
    private final ServiceTokenProvider serviceTokenProvider;

    public ShiftRequestClient(
            WebClient.Builder webClientBuilder,
            ServiceProperties serviceProperties,
            ServiceTokenProvider serviceTokenProvider) {
        this.serviceProperties = serviceProperties;
        this.serviceTokenProvider = serviceTokenProvider;
        this.webClient = webClientBuilder
                .baseUrl(serviceProperties.getBookingService().getBaseUrl())
                .build();
    }

    /** Reads a shift request using the caller's forwarded JWT so booking-service enforces access. */
    @Retry(name = "booking-service")
    public ShiftRequestView getShiftRequest(UUID requestId) {
        logger.info("Loading shift request details from booking-service for requestId={}", requestId);
        try {
            ShiftRequestView view = webClient.get()
                    .uri("/api/shift-requests/{requestId}", requestId)
                    .retrieve()
                    .bodyToMono(ShiftRequestView.class)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
            if (view == null) {
                throw new BookingServiceException(
                        "Booking service returned an empty shift request",
                        HttpStatus.BAD_GATEWAY.value(), null, null);
            }
            return view;
        } catch (WebClientResponseException e) {
            throw classifyResponseException("load shift request", requestId, e);
        } catch (BookingServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error loading shift requestId={} from booking-service; exception type: {}",
                    requestId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    @CircuitBreaker(name = "booking-service", fallbackMethod = "createRequestFallback")
    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary createRequest(
            UUID bookingId, UUID carerId, long termsVersion, String idempotencyKey) {
        logger.info("Creating shift request on booking-service for bookingId={}", bookingId);
        String serviceJwt = serviceTokenProvider.getOrchestratorToken();
        try {
            ShiftRequestTicketSummary ticket = webClient.post()
                    .uri("/api/shift-requests")
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        headers.set(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
                        if (idempotencyKey != null) {
                            headers.set(IdempotencyKeys.HEADER_NAME, idempotencyKey);
                        }
                    })
                    .bodyValue(new CreatePayload(bookingId, carerId, termsVersion))
                    .retrieve()
                    .bodyToMono(ShiftRequestTicketSummary.class)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
            return requireTicket(ticket, "create shift request");
        } catch (WebClientResponseException e) {
            throw classifyResponseException("create shift request", bookingId, e);
        } catch (ServiceTokenAcquisitionException | BookingServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error creating shift request for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary reserveRequest(UUID requestId, int attempt) {
        logger.info("Confirming reserved time on booking-service for requestId={} attempt={}", requestId, attempt);
        return postOrchestratorStep("/api/shift-requests/{requestId}/reserve", requestId,
                new AttemptPayload(attempt), "reserve shift request");
    }

    @CircuitBreaker(name = "booking-service", fallbackMethod = "chooseRequestFallback")
    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary chooseRequest(UUID requestId) {
        logger.info("Choosing applicant on booking-service for requestId={}", requestId);
        return postOrchestratorStep("/api/shift-requests/{requestId}/choose", requestId,
                null, "choose shift request");
    }

    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary confirmRequest(UUID requestId, int attempt) {
        logger.info("Confirming shift request on booking-service for requestId={} attempt={}", requestId, attempt);
        return postOrchestratorStep("/api/shift-requests/{requestId}/confirm", requestId,
                new AttemptPayload(attempt), "confirm shift request");
    }

    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary endRequest(UUID requestId, String ending, Integer attempt, String reason) {
        // Never log free-text decline reason
        logger.info("Ending shift request on booking-service for requestId={} ending={}", requestId, ending);
        return postOrchestratorStep("/api/shift-requests/{requestId}/end", requestId,
                new EndPayload(ending, attempt, reason), "end shift request");
    }

    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary markReleased(UUID requestId, int attempt) {
        logger.info("Marking shift request time released on booking-service for requestId={} attempt={}",
                requestId, attempt);
        return postOrchestratorStep("/api/shift-requests/{requestId}/released", requestId,
                new AttemptPayload(attempt), "mark shift request released");
    }

    /** Repair job: lists stuck RESERVING and ready-to-release RELEASING requests via internal:reconcile. */
    @Retry(name = "booking-service")
    public PageResponse<ShiftRequestTicketSummary> getUnfinished(int page, int size) {
        String serviceJwt = serviceTokenProvider.getReconcilerToken();
        try {
            PageResponse<ShiftRequestTicketSummary> response = webClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/shift-requests/unfinished")
                            .queryParam("page", page)
                            .queryParam("size", size)
                            .build())
                    .header(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .retrieve()
                    .bodyToMono(TICKET_PAGE_TYPE)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
            if (response == null) {
                throw new BookingServiceException(
                        "Booking service returned empty unfinished shift requests page",
                        HttpStatus.BAD_GATEWAY.value(), null, null);
            }
            return response;
        } catch (WebClientResponseException e) {
            throw classifyResponseException("list unfinished shift requests", null, e);
        } catch (ServiceTokenAcquisitionException | BookingServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error listing unfinished shift requests; exception type: {}",
                    e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    /** Repair job: moves a stuck RESERVING request out of RESERVING before removing its block. */
    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary repairRequest(UUID requestId, int attempt) {
        logger.info("Repairing stuck shift request on booking-service for requestId={} attempt={}",
                requestId, attempt);
        return postReconcilerStep("/api/shift-requests/{requestId}/repair", requestId,
                new AttemptPayload(attempt), "repair shift request");
    }

    /** Repair job: marks a released time block as RELEASED via internal:reconcile. */
    @Retry(name = "booking-service")
    public ShiftRequestTicketSummary reconcileMarkReleased(UUID requestId, int attempt) {
        logger.info("Marking shift request time released via reconciler for requestId={} attempt={}",
                requestId, attempt);
        return postReconcilerStep("/api/shift-requests/{requestId}/released", requestId,
                new AttemptPayload(attempt), "mark shift request released");
    }

    private ShiftRequestTicketSummary postOrchestratorStep(
            String uriTemplate, UUID requestId, Object body, String action) {
        String serviceJwt = serviceTokenProvider.getOrchestratorToken();
        try {
            WebClient.RequestBodySpec spec = webClient.post()
                    .uri(uriTemplate, requestId)
                    .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + serviceJwt);
            WebClient.ResponseSpec responseSpec = body != null
                    ? spec.contentType(MediaType.APPLICATION_JSON).bodyValue(body).retrieve()
                    : spec.retrieve();
            ShiftRequestTicketSummary ticket = responseSpec
                    .bodyToMono(ShiftRequestTicketSummary.class)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
            return requireTicket(ticket, action);
        } catch (WebClientResponseException e) {
            throw classifyResponseException(action, requestId, e);
        } catch (ServiceTokenAcquisitionException | BookingServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error executing {} for requestId={}; exception type: {}",
                    action, requestId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    private ShiftRequestTicketSummary postReconcilerStep(
            String uriTemplate, UUID requestId, Object body, String action) {
        String serviceJwt = serviceTokenProvider.getReconcilerToken();
        try {
            ShiftRequestTicketSummary ticket = webClient.post()
                    .uri(uriTemplate, requestId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, SanitasJwtClaims.BEARER_PREFIX + serviceJwt)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(ShiftRequestTicketSummary.class)
                    .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                    .block();
            return requireTicket(ticket, action);
        } catch (WebClientResponseException e) {
            throw classifyResponseException(action, requestId, e);
        } catch (ServiceTokenAcquisitionException | BookingServiceException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error executing {} for requestId={}; exception type: {}",
                    action, requestId, e.getClass().getSimpleName());
            throw new RetryableBookingServiceException(
                    "Booking service request failed", HttpStatus.SERVICE_UNAVAILABLE.value(), null, e);
        }
    }

    private static ShiftRequestTicketSummary requireTicket(ShiftRequestTicketSummary ticket, String action) {
        if (ticket == null) {
            throw new BookingServiceException(
                    "Booking service returned empty response for " + action,
                    HttpStatus.BAD_GATEWAY.value(), null, null);
        }
        return ticket;
    }

    private static BookingServiceException classifyResponseException(
            String action, UUID id, WebClientResponseException e) {
        int statusCode = e.getStatusCode().value();
        String responseBody = e.getResponseBodyAsString();
        String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(responseBody);
        String detail = ApiProblemDetails.extractDownstreamDetail(responseBody, statusCode);
        logger.warn("Booking service rejected {} (id={}) with HTTP {} (reasonCode={})",
                action, id, statusCode, reasonCode);
        if (isRetryableStatus(statusCode)) {
            return new RetryableBookingServiceException(detail, statusCode, reasonCode, e);
        }
        return new BookingClientException(detail, statusCode, reasonCode, e);
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode >= 500 || statusCode == 408 || statusCode == 429;
    }

    public ShiftRequestTicketSummary createRequestFallback(
            UUID bookingId, UUID carerId, long termsVersion, String idempotencyKey, CallNotPermittedException ex) {
        logger.error("Booking service circuit breaker activated during shift request creation for bookingId={}", bookingId);
        throw new BookingServiceException(
                "Booking service is currently unavailable", HttpStatus.SERVICE_UNAVAILABLE.value(), null, ex);
    }

    public ShiftRequestTicketSummary chooseRequestFallback(UUID requestId, CallNotPermittedException ex) {
        logger.error("Booking service circuit breaker activated during shift request choose for requestId={}", requestId);
        throw new BookingServiceException(
                "Booking service is currently unavailable", HttpStatus.SERVICE_UNAVAILABLE.value(), null, ex);
    }

    private record CreatePayload(UUID bookingId, UUID carerId, long termsVersion) {
    }

    private record AttemptPayload(int attempt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record EndPayload(String ending, Integer attempt, String reason) {
    }
}
