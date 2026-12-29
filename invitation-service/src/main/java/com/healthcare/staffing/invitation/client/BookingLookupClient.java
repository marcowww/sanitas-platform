package com.healthcare.staffing.invitation.client;

import com.healthcare.staffing.invitation.config.InvitationServiceProperties;
import com.healthcare.staffing.invitation.dto.BookingSummary;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

@Component
public class BookingLookupClient {

    private static final Logger logger = LoggerFactory.getLogger(BookingLookupClient.class);

    private final WebClient webClient;
    private final InvitationServiceProperties properties;

    public BookingLookupClient(WebClient.Builder webClientBuilder, InvitationServiceProperties properties) {
        this.properties = properties;
        this.webClient = webClientBuilder
                .baseUrl(properties.getBookingService().getBaseUrl())
                .build();
    }

    public BookingSummary getBooking(UUID bookingId) {
        logger.info("Loading authoritative booking details for bookingId={}", bookingId);
        BookingSummary booking;
        try {
            booking = webClient.get()
                    .uri("/api/bookings/{bookingId}", bookingId)
                    .retrieve()
                    .bodyToMono(BookingSummary.class)
                    .timeout(Duration.ofMillis(properties.getBookingService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            logger.warn("Booking service returned HTTP {} for bookingId={}", statusCode, bookingId);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error calling booking-service for bookingId={}; exception type: {}",
                    bookingId, e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Booking service is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }

        if (booking == null
                || booking.startTime() == null
                || booking.endTime() == null
                || !booking.endTime().isAfter(booking.startTime())
                || booking.hourlyRate() == null
                || booking.hourlyRate().compareTo(BigDecimal.ZERO) <= 0) {
            logger.error("Booking service returned invalid booking payload for bookingId={}", bookingId);
            throw new DownstreamServiceException(
                    "Booking service returned invalid shift details",
                    HttpStatus.BAD_GATEWAY.value(),
                    null);
        }

        return booking;
    }
}
