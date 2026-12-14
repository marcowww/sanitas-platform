package com.healthcare.staffing.orchestration;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class BookingOrchestrationIntegrationTest {

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("services.booking-service.base-url", () -> wireMock.baseUrl());
        registry.add("services.carer-service.base-url", () -> wireMock.baseUrl());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void resetState() {
        wireMock.resetAll();
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void assignCarer_HappyPath_BooksShiftAndBlocksAvailability() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-15T08:00:00",
                  "endTime": "2027-01-15T16:00:00"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$.carerId").value(carerId.toString()));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
    }

    @Test
    void assignCarer_AvailabilityConflict_TriggersPulloutCompensationAndPreservesErrorReason() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serverError().withBody("Carer has overlapping availability blocks during this time")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-15T08:00:00",
                  "endTime": "2027-01-15T16:00:00"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error", containsString("overlapping availability blocks")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_CompensationAlsoFails_SurfacesManualInterventionError() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serverError().withBody("Availability store error")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(serverError().withBody("Booking service unavailable")));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-15T08:00:00",
                  "endTime": "2027-01-15T16:00:00"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("Carer assignment failed and rollback failed. Manual intervention required."));
    }

    @Test
    void assignCarer_OpenForwardCircuitBreaker_DoesNotBlockPulloutCompensation() throws Exception {
        // Trigger 3 failed forward bookings + 2 successful bookings to reach minimumNumberOfCalls=5
        // with 60% failure rate (> 50% threshold), opening the forward 'booking-service' breaker right
        // after the second success; when Phase 2 then fails, pullout compensation must still execute.
        for (int i = 0; i < 3; i++) {
            UUID failedBookingId = UUID.randomUUID();
            UUID carerId = UUID.randomUUID();
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + failedBookingId + "/book"))
                    .willReturn(serverError().withBody("Already booked")));
            mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "bookingId": "%s",
                                      "carerId": "%s",
                                      "bookedBy": "synthetic-admin",
                                      "startTime": "2027-01-15T08:00:00",
                                      "endTime": "2027-01-15T16:00:00"
                                    }
                                    """.formatted(failedBookingId, carerId)))
                    .andExpect(status().isBadRequest());
        }

        UUID okBookingId = UUID.randomUUID();
        UUID okCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + okBookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + okCarerId + "/availability/block"))
                .willReturn(noContent()));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin",
                                  "startTime": "2027-01-15T08:00:00",
                                  "endTime": "2027-01-15T16:00:00"
                                }
                                """.formatted(okBookingId, okCarerId)))
                .andExpect(status().isOk());

        UUID compensatedBookingId = UUID.randomUUID();
        UUID compensatedCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + compensatedBookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + compensatedCarerId + "/availability/block"))
                .willReturn(serverError().withBody("Overlapping block")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin",
                                  "startTime": "2027-01-15T08:00:00",
                                  "endTime": "2027-01-15T16:00:00"
                                }
                                """.formatted(compensatedBookingId, compensatedCarerId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Overlapping block")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout")));
    }

    @Test
    void assignCarer_PropagatesCorrelationIdAndScrubsPiiFromLogsAndErrorResponses(CapturedOutput output) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String correlationId = "corr-phase1-rm30-check";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serverError().withBody(
                        "Overlap for secret.carer@example.test (+447700900555) on overlapping availability blocks")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "SECRET_ACTOR_MARKER",
                  "startTime": "2027-01-15T08:00:00",
                  "endTime": "2027-01-15T16:00:00"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(CorrelationIds.HEADER_NAME, correlationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, correlationId))
                .andExpect(jsonPath("$.error", containsString("overlapping availability blocks")))
                .andExpect(jsonPath("$.error", not(containsString("secret.carer@example.test"))))
                .andExpect(jsonPath("$.error", not(containsString("447700900555"))));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo(correlationId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo(correlationId)));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo(correlationId)));

        String logs = output.getOut();
        assertTrue(logs.contains("[corr=" + correlationId + "]"));
        assertTrue(logs.contains(bookingId.toString()));
        assertFalse(logs.contains(carerId.toString()));
        assertFalse(logs.contains("SECRET_ACTOR_MARKER"));
        assertFalse(logs.contains("secret.carer@example.test"));
        assertFalse(logs.contains("447700900555"));
    }
}
