package com.healthcare.staffing.orchestration.client;

import com.healthcare.staffing.orchestration.config.ServiceProperties;
import com.healthcare.staffing.orchestration.dto.BookCarerRequest;
import com.healthcare.staffing.orchestration.dto.PulloutCarerRequest;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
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
import java.util.UUID;

@Component
public class BookingServiceClient {
    
    private static final Logger logger = LoggerFactory.getLogger(BookingServiceClient.class);
    
    private final WebClient webClient;
    private final ServiceProperties serviceProperties;
    
    @Autowired
    public BookingServiceClient(WebClient.Builder webClientBuilder, ServiceProperties serviceProperties) {
        this.serviceProperties = serviceProperties;
        this.webClient = webClientBuilder
            .baseUrl(serviceProperties.getBookingService().getBaseUrl())
            .build();
    }
    
    @CircuitBreaker(name = "booking-service", fallbackMethod = "bookCarerFallback")
    @Retry(name = "booking-service")
    public void bookCarer(UUID bookingId, UUID carerId, String bookedBy) {
        logger.info("Calling booking service to book carer for bookingId={}", bookingId);
        
        BookCarerRequest request = new BookCarerRequest(carerId, bookedBy);
        
        try {
            webClient.post()
                .uri("/api/bookings/{bookingId}/book", bookingId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                .block();
                
            logger.info("Successfully booked carer for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            logger.error("Booking service rejected carer assignment for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            throw new BookingServiceException(
                    "Failed to book carer: " + ApiProblemDetails.extractDownstreamDetail(
                            e.getResponseBodyAsString(), statusCode),
                    statusCode,
                    e);
        } catch (Exception e) {
            logger.error("Error calling booking service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new BookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }
    
    // Compensation path: intentionally NOT gated by the forward 'booking-service' circuit breaker
    // so prior booking failures cannot short-circuit rollback and leave a booking stuck BOOKED.
    @Retry(name = "booking-service")
    public void pulloutCarer(UUID bookingId, UUID carerId, String reason, String pulloutBy) {
        logger.info("Calling booking service to pull out carer for bookingId={}", bookingId);
        
        PulloutCarerRequest request = new PulloutCarerRequest(carerId, reason, pulloutBy);
        
        try {
            webClient.post()
                .uri("/api/bookings/{bookingId}/pullout", bookingId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(serviceProperties.getBookingService().getTimeout()))
                .block();
                
            logger.info("Successfully pulled out carer for bookingId={}", bookingId);
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            logger.error("Booking service rejected carer pullout for bookingId={} with HTTP status {}",
                    bookingId, statusCode);
            throw new BookingServiceException(
                    "Failed to pullout carer: " + ApiProblemDetails.extractDownstreamDetail(
                            e.getResponseBodyAsString(), statusCode),
                    statusCode,
                    e);
        } catch (Exception e) {
            logger.error("Error calling booking service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new BookingServiceException(
                    "Booking service request failed",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }
    
    // Fallback method (narrowed to CallNotPermittedException so downstream domain errors propagate intact)
    public void bookCarerFallback(UUID bookingId, UUID carerId, String bookedBy, CallNotPermittedException ex) {
        logger.error("Booking service circuit breaker activated for bookingId={}", bookingId);
        throw new BookingServiceException(
                "Booking service is currently unavailable",
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                ex);
    }
    
    public static class BookingServiceException extends DownstreamServiceException {
        public BookingServiceException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }
    }
}
