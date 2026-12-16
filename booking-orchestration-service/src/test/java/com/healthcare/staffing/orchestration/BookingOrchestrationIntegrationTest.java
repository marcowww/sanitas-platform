package com.healthcare.staffing.orchestration;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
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
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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

    private void stubBookingLookup(UUID bookingId, UUID carerId, String startTime, String endTime) {
        stubBookingLookupWithState(bookingId, "BOOKED", carerId, startTime, endTime);
    }

    private void stubBookingLookupWithState(
            UUID bookingId, String status, UUID assignedCarerId, String startTime, String endTime) {
        String assignedCarerJson = assignedCarerId == null ? "null" : "\"" + assignedCarerId + "\"";
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "%s",
                          "endTime": "%s",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "status": "%s",
                          "assignedCarerId": %s
                        }
                        """.formatted(bookingId, UUID.randomUUID(), startTime, endTime, status, assignedCarerJson))));
    }

    @Test
    void assignCarer_HappyPath_BooksShiftAndBlocksAvailability() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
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
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-01-15T08:00:00")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-01-15T16:00:00")))
                .withRequestBody(matchingJsonPath("$.blockedBy", equalTo("synthetic-admin"))));
    }

    @Test
    void assignCarer_WithoutClientTimes_LoadsAuthoritativeBookingTimesAndBlocksAvailability() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-02-10T09:00:00", "2027-02-10T17:30:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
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
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-02-10T09:00:00")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-02-10T17:30:00")))
                .withRequestBody(matchingJsonPath("$.blockedBy", equalTo("synthetic-admin"))));
    }

    @Test
    void assignCarer_WithSpoofedClientTimes_IgnoresClientTimesAndUsesAuthoritativeBookingTimes() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-03-20T07:00:00", "2027-03-20T19:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        // Even an inverted legacy client time range is ignored in favor of authoritative booking times
        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-01T18:00:00",
                  "endTime": "2027-01-01T08:00:00"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-03-20T07:00:00")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-03-20T19:00:00")))
                .withRequestBody(matchingJsonPath("$.blockedBy", equalTo("synthetic-admin"))));
    }

    @Test
    void assignCarer_ValidationFailure_ReturnsProblemDetailWithFieldErrors() throws Exception {
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(CorrelationIds.HEADER_NAME, "corr-orch-400")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-orch-400"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.title").value("Validation Failed"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.correlationId").value("corr-orch-400"))
                .andExpect(jsonPath("$.errors", hasSize(3)));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "   ",
                                  "startTime": "2027-01-15T16:00:00",
                                  "endTime": "2027-01-15T08:00:00"
                                }
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(1)))
                .andExpect(jsonPath("$.errors[*].message", hasItem("bookedBy is required")));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors", hasSize(4)));
    }

    @Test
    void assignCarer_BookingNotFound_ReturnsProblemDetailNotFound() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(aResponse()
                        .withStatus(404)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":404,\"detail\":\"Booking not found: " + bookingId + "\"}")));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(CorrelationIds.HEADER_NAME, "corr-orch-404")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_NOT_FOUND))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail", containsString("Booking not found: " + bookingId)))
                .andExpect(jsonPath("$.correlationId").value("corr-orch-404"));

        wireMock.verify(0, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
    }

    @Test
    void assignCarer_BookingLookupServerErrorAfterBook_RollsBackBookingAndReturnsBadGateway() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(serverError().withBody("Booking read failure")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.detail", containsString("Failed to load booking")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_BookingLookupInvalidTimeRangeAfterBook_RollsBackBookingAndReturnsBadGateway() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T16:00:00", "2027-01-15T08:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.detail", containsString("invalid shift time range")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_BookingLookupAndRollbackBothFail_SurfacesUnknownOutcomeProblemDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(serverError().withBody("Booking read failure")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(serverError().withBody("Rollback unavailable")));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.title").value("Manual Intervention Required"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                .andExpect(jsonPath("$.detail").value("Carer assignment failed and rollback failed. Manual intervention required."));

        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
    }

    @Test
    void assignCarer_AvailabilityConflict_TriggersPulloutCompensationAndReturnsConflictProblemDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse()
                        .withStatus(409)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Carer has overlapping availability blocks during this time\"}")));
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
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail", containsString("overlapping availability blocks")))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_CompensationAlsoFails_SurfacesUnknownOutcomeProblemDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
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
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.title").value("Manual Intervention Required"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                .andExpect(jsonPath("$.detail").value("Carer assignment failed and rollback failed. Manual intervention required."));
    }

    @Test
    void assignCarer_OpenForwardCircuitBreaker_ReturnsServiceUnavailableAndDoesNotBlockPulloutCompensation() throws Exception {
        // Trigger 3 failed forward bookings + 2 successful bookings to reach minimumNumberOfCalls=5
        // with 60% failure rate (> 50% threshold), opening the forward 'booking-service' breaker right
        // after the second success; when Phase 2 then fails, post-book lookup and pullout compensation
        // must still execute.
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
                                      "bookedBy": "synthetic-admin"
                                    }
                                    """.formatted(failedBookingId, carerId)))
                    .andExpect(status().isBadGateway());
        }

        UUID okBookingId = UUID.randomUUID();
        UUID okCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + okBookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(okBookingId, okCarerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + okCarerId + "/availability/block"))
                .willReturn(noContent()));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(okBookingId, okCarerId)))
                .andExpect(status().isOk());

        UUID compensatedBookingId = UUID.randomUUID();
        UUID compensatedCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + compensatedBookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(compensatedBookingId, compensatedCarerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + compensatedCarerId + "/availability/block"))
                .willReturn(aResponse().withStatus(409).withBody("Overlapping block")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(compensatedBookingId, compensatedCarerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("Overlapping block")));

        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + compensatedBookingId)));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout")));

        // Next forward call hits the open circuit breaker and returns 503 Service Unavailable
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));
    }

    @Test
    void assignCarer_PropagatesCorrelationIdAndScrubsPiiFromLogsAndErrorResponses(CapturedOutput output) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String correlationId = "corr-phase1-rm30-check";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00", "2027-01-15T16:00:00");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse().withStatus(409).withBody(
                        "Overlap for secret.carer@example.test (+447700900555) on overlapping availability blocks")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "SECRET_ACTOR_MARKER"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(CorrelationIds.HEADER_NAME, correlationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(CorrelationIds.HEADER_NAME, correlationId))
                .andExpect(jsonPath("$.correlationId").value(correlationId))
                .andExpect(jsonPath("$.detail", containsString("overlapping availability blocks")))
                .andExpect(jsonPath("$.detail", not(containsString("secret.carer@example.test"))))
                .andExpect(jsonPath("$.detail", not(containsString("447700900555"))));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo(correlationId)));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId))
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

    @Test
    void assignCarer_BookingCancelledBeforeLookup_ReturnsConflictWithoutBlockingOrCompensation() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookupWithState(bookingId, "CANCELLED", null, "2027-03-20T07:00:00", "2027-03-20T19:00:00");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_BookingReassignedBeforeLookup_ReturnsConflictWithoutBlockingOrCompensation() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookupWithState(bookingId, "BOOKED", otherCarerId, "2027-03-20T07:00:00", "2027-03-20T19:00:00");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }
}
