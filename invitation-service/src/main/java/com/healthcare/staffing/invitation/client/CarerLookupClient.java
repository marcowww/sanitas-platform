package com.healthcare.staffing.invitation.client;

import com.healthcare.staffing.invitation.config.InvitationServiceProperties;
import com.healthcare.staffing.invitation.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.invitation.dto.CarerSummary;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
public class CarerLookupClient {

    private static final Logger logger = LoggerFactory.getLogger(CarerLookupClient.class);

    private final WebClient webClient;
    private final InvitationServiceProperties properties;

    public CarerLookupClient(WebClient.Builder webClientBuilder, InvitationServiceProperties properties) {
        this.properties = properties;
        this.webClient = webClientBuilder
                .baseUrl(properties.getCarerService().getBaseUrl())
                .build();
    }

    public CarerSummary getCarer(UUID carerId) {
        logger.info("Loading authoritative carer profile from carer-service");
        CarerSummary carer;
        try {
            carer = webClient.get()
                    .uri("/api/carers/{carerId}", carerId)
                    .retrieve()
                    .bodyToMono(CarerSummary.class)
                    .timeout(Duration.ofMillis(properties.getCarerService().getTimeout()))
                    .block();
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            logger.warn("Carer service returned HTTP {} during carer lookup", statusCode);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error calling carer-service; exception type: {}", e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Carer service is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }

        if (carer == null) {
            throw new DownstreamServiceException(
                    "Carer service returned an empty carer profile",
                    HttpStatus.BAD_GATEWAY.value(),
                    null);
        }
        return carer;
    }

    public List<AvailabilityBlockSummary> getAvailabilityBlocks(UUID carerId) {
        logger.info("Loading authoritative carer availability blocks from carer-service");
        try {
            List<AvailabilityBlockSummary> blocks = webClient.get()
                    .uri("/api/carers/{carerId}/availability/blocks", carerId)
                    .retrieve()
                    .bodyToMono(new ParameterizedTypeReference<List<AvailabilityBlockSummary>>() {})
                    .timeout(Duration.ofMillis(properties.getCarerService().getTimeout()))
                    .block();
            return blocks == null ? List.of() : blocks;
        } catch (WebClientResponseException e) {
            int statusCode = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            String detail = ApiProblemDetails.extractDownstreamDetail(body, statusCode);
            String reasonCode = ApiProblemDetails.extractDownstreamReasonCode(body);
            logger.warn("Carer service returned HTTP {} during availability lookup", statusCode);
            throw new DownstreamServiceException(detail, statusCode, false, reasonCode, e);
        } catch (Exception e) {
            logger.error("Error loading availability blocks from carer-service; exception type: {}",
                    e.getClass().getSimpleName());
            throw new DownstreamServiceException(
                    "Carer service is currently unavailable",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
    }
}
