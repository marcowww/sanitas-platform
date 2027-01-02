package com.healthcare.staffing.orchestration;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.healthcare.staffing.orchestration.security.OAuth2ServiceTokenProvider;
import com.healthcare.staffing.orchestration.service.ShiftRequestOrchestrationService;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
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
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(BookingOrchestrationIntegrationTest.TestSecurityConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class ShiftRequestOrchestrationIntegrationTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("services.booking-service.base-url", () -> wireMock.baseUrl());
        registry.add("services.carer-service.base-url", () -> wireMock.baseUrl());
        registry.add("services.booking-service.timeout", () -> "500");
        registry.add("services.carer-service.timeout", () -> "500");
        registry.add("resilience4j.retry.instances.booking-service.waitDuration", () -> "20ms");
        registry.add("resilience4j.retry.instances.carer-service.waitDuration", () -> "20ms");
        registry.add("spring.security.oauth2.client.provider.sanitas-oidc.token-uri",
                () -> wireMock.baseUrl() + "/oauth2/token");
        registry.add("sanitas.shift-requests.repair-job.enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ShiftRequestOrchestrationService shiftRequestOrchestrationService;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private OAuth2AuthorizedClientService authorizedClientService;

    @Autowired
    private BookingOrchestrationIntegrationTest.TestJwtSupport jwtTestSupport;

    private UUID carerId;
    private String carerJwt;
    private String managerJwt;
    private String orchestratorToken;
    private String reconcilerToken;

    @BeforeEach
    void resetState() {
        wireMock.resetAll();
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        authorizedClientService.removeAuthorizedClient(
                OAuth2ServiceTokenProvider.CLIENT_REGISTRATION_ID,
                OAuth2ServiceTokenProvider.PRINCIPAL_NAME);
        authorizedClientService.removeAuthorizedClient(
                OAuth2ServiceTokenProvider.RECONCILER_CLIENT_REGISTRATION_ID,
                OAuth2ServiceTokenProvider.RECONCILER_PRINCIPAL_NAME);

        carerId = UUID.randomUUID();
        carerJwt = jwtTestSupport.signUserJwt(
                "carer-sub-1", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);
        managerJwt = jwtTestSupport.signUserJwt(
                "fm-sub-1", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        orchestratorToken = jwtTestSupport.signM2mJwt(
                "booking-orchestration-service", SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE);
        reconcilerToken = jwtTestSupport.signM2mJwt(
                "booking-orchestration-reconciler", SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE);

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .withRequestBody(containing("internal%3Aorchestrate"))
                .willReturn(okJson("""
                        {
                          "access_token": "%s",
                          "token_type": "Bearer",
                          "expires_in": 3600,
                          "scope": "internal:orchestrate"
                        }
                        """.formatted(orchestratorToken))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .withRequestBody(containing("internal%3Areconcile"))
                .willReturn(okJson("""
                        {
                          "access_token": "%s",
                          "token_type": "Bearer",
                          "expires_in": 3600,
                          "scope": "internal:reconcile"
                        }
                        """.formatted(reconcilerToken))));
    }

    private void stubEligibleCarerAndOpenBooking(UUID bookingId, String status) {
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "grade": "RN",
                          "qualifications": ["BLS", "ACLS"],
                          "location": "London",
                          "latitude": 51.5074,
                          "longitude": -0.1278,
                          "visaStatus": "CITIZEN",
                          "maxTravelDistance": 30,
                          "status": "ACTIVE"
                        }
                        """.formatted(carerId, ORG_A))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId + "/availability/blocks"))
                .willReturn(okJson("[]")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-06-04T08:00:00Z",
                          "endTime": "2027-06-04T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "latitude": 51.5150,
                          "longitude": -0.1410,
                          "requiredQualifications": ["BLS"],
                          "status": "%s",
                          "assignedCarerId": null,
                          "termsVersion": 2
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, status))));
    }

    private static String ticketJson(
            UUID id, UUID bookingId, UUID carerId, String way, String state, String timeState,
            int attempt, String releaseNotBefore, boolean blockMayStillArrive) {
        String token = attempt > 0 ? "\"shift-request:" + id + ":" + attempt + "\"" : "null";
        String rnb = releaseNotBefore != null ? "\"" + releaseNotBefore + "\"" : "null";
        return """
                {
                  "id": "%s",
                  "bookingId": "%s",
                  "carerId": "%s",
                  "way": "%s",
                  "state": "%s",
                  "timeState": "%s",
                  "attempt": %d,
                  "assignmentToken": %s,
                  "deadline": "2027-06-02T08:00:00Z",
                  "startTime": "2027-06-04T08:00:00Z",
                  "endTime": "2027-06-04T16:00:00Z",
                  "releaseNotBefore": %s,
                  "blockMayStillArrive": %s
                }
                """.formatted(id, bookingId, carerId, way, state, timeState, attempt, token, rnb, blockMayStillArrive);
    }

    private static String viewJson(
            UUID id, UUID bookingId, UUID carerId, String way, String state, boolean beingReserved, int attempt) {
        return """
                {
                  "id": "%s",
                  "bookingId": "%s",
                  "organisationId": "%s",
                  "facilityId": "%s",
                  "carerId": "%s",
                  "way": "%s",
                  "state": "%s",
                  "askedAt": "2027-06-01T08:00:00Z",
                  "deadline": "2027-06-02T08:00:00Z",
                  "beingReserved": %s,
                  "attempt": %d,
                  "termsVersion": 2,
                  "shift": "DAY",
                  "startTime": "2027-06-04T08:00:00Z",
                  "endTime": "2027-06-04T16:00:00Z",
                  "grade": "RN",
                  "hourlyRate": 35.00,
                  "location": "London"
                }
                """.formatted(id, bookingId, ORG_A, FAC_1, carerId, way, state, beingReserved, attempt);
    }

    @Test
    void takeHoldFlowSendsDualJwtAndBlockTokenAndRetries503TryAgainShortly() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        String expectedToken = "shift-request:" + requestId + ":1";
        stubEligibleCarerAndOpenBooking(bookingId, "OPEN");

        // First create attempt gets 503 TRY_AGAIN_SHORTLY (row busy), Resilience4j retry succeeds
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests"))
                .inScenario("create-retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(503)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":503,\"detail\":\"Busy\",\"reasonCode\":\"TRY_AGAIN_SHORTLY\"}"))
                .willSetStateTo("created"));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests"))
                .inScenario("create-retry")
                .whenScenarioStateIs("created")
                .willReturn(okJson(ticketJson(requestId, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true))));

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + requestId + "/reserve"))
                .willReturn(okJson(ticketJson(requestId, bookingId, carerId, "HOLD", "WAITING", "RESERVED", 1, null, false))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/shift-requests/" + requestId))
                .willReturn(okJson(viewJson(requestId, bookingId, carerId, "HOLD", "WAITING", false, 1))));

        mockMvc.perform(post("/api/booking-orchestration/shift-requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt)
                        .header(IdempotencyKeys.HEADER_NAME, "take-key-1")
                        .header(CorrelationIds.HEADER_NAME, "corr-sr-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"%s\",\"termsVersion\":2}".formatted(bookingId)))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-sr-1"))
                .andExpect(jsonPath("$.id").value(requestId.toString()))
                .andExpect(jsonPath("$.way").value("HOLD"))
                .andExpect(jsonPath("$.beingReserved").value(false));

        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/shift-requests"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + carerJwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + orchestratorToken))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo("take-key-1"))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-sr-1")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + carerJwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + orchestratorToken))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(expectedToken))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo("sr-blk-" + requestId + "-1")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/shift-requests/" + requestId + "/reserve"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + carerJwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + orchestratorToken))
                .withRequestBody(matchingJsonPath("$.attempt", equalTo("1"))));
    }

    @Test
    void endpointsEnforceRolesAndKeepDeclineReasonOutOfLogs(CapturedOutput output) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        String secretReason = "PRIVATE-DECLINE-REASON-12345";

        // Manager cannot take or withdraw a shift -> 403
        mockMvc.perform(post("/api/booking-orchestration/shift-requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + managerJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"%s\",\"termsVersion\":0}".formatted(bookingId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/booking-orchestration/shift-requests/{id}/withdraw", requestId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + managerJwt))
                .andExpect(status().isForbidden());

        // Carer cannot accept or decline -> 403
        mockMvc.perform(post("/api/booking-orchestration/shift-requests/{id}/accept", requestId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/booking-orchestration/shift-requests/{id}/decline", requestId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"nope\"}"))
                .andExpect(status().isForbidden());

        // Manager declines with reason -> released immediately with token, reason never logged
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + requestId + "/end"))
                .willReturn(okJson(ticketJson(requestId, bookingId, carerId, "HOLD", "DECLINED", "RELEASING", 1, "2027-06-01T08:00:10Z", false))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + requestId + "/released"))
                .willReturn(okJson(ticketJson(requestId, bookingId, carerId, "HOLD", "DECLINED", "RELEASED", 1, null, false))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/shift-requests/" + requestId))
                .willReturn(okJson(viewJson(requestId, bookingId, carerId, "HOLD", "DECLINED", false, 1))));

        mockMvc.perform(post("/api/booking-orchestration/shift-requests/{id}/decline", requestId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + managerJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"%s\"}".formatted(secretReason)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("DECLINED"));

        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo("shift-request:" + requestId + ":1")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/shift-requests/" + requestId + "/released")));
        assertThat(output.getAll(), not(containsString(secretReason)));
    }

    @Test
    void acceptApplyAndRepairJobUseExpectedTokensAndM2mCredentials() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        stubEligibleCarerAndOpenBooking(bookingId, "HELD");

        // 1. Accept APPLY where confirm is refused (shift cancelled mid-flight -> request CLOSED) -> releases tokenised block via reconciler
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/shift-requests/" + requestId))
                .inScenario("accept-confirm-refused")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(okJson(viewJson(requestId, bookingId, carerId, "APPLY", "WAITING", false, 0))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/shift-requests/" + requestId))
                .inScenario("accept-confirm-refused")
                .whenScenarioStateIs("closed")
                .willReturn(okJson(viewJson(requestId, bookingId, carerId, "APPLY", "CLOSED", false, 1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + requestId + "/choose"))
                .willReturn(okJson(ticketJson(requestId, bookingId, carerId, "APPLY", "CHOSEN", "RESERVING", 1, null, true))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + requestId + "/confirm"))
                .inScenario("accept-confirm-refused")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(409)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"No longer waiting\",\"reasonCode\":\"REQUEST_NOT_WAITING\"}"))
                .willSetStateTo("closed"));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/shift-requests/{id}/accept", requestId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + managerJwt))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.REQUEST_NOT_WAITING));

        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER)
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo("shift-request:" + requestId + ":1")));

        // 2. Repair job uses M2M-only internal:reconcile to repair stuck RESERVING, unblock by token, and mark RELEASED
        UUID stuckId = UUID.randomUUID();
        UUID stuckBooking = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/api/shift-requests/unfinished"))
                .willReturn(okJson("""
                        {
                          "content": [%s],
                          "page": 0,
                          "size": 100,
                          "totalElements": 1,
                          "totalPages": 1,
                          "first": true,
                          "last": true
                        }
                        """.formatted(ticketJson(stuckId, stuckBooking, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true)))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + stuckId + "/repair"))
                .willReturn(okJson(ticketJson(stuckId, stuckBooking, carerId, "HOLD", "CLOSED", "RELEASING", 1, "2020-01-01T00:00:00Z", true))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/shift-requests/" + stuckId + "/released"))
                .willReturn(okJson(ticketJson(stuckId, stuckBooking, carerId, "HOLD", "CLOSED", "RELEASED", 1, null, false))));

        assertEquals(1, shiftRequestOrchestrationService.runRepairCycle());

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/api/shift-requests/unfinished"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/shift-requests/" + stuckId + "/repair"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo("shift-request:" + stuckId + ":1")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/shift-requests/" + stuckId + "/released"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));
    }

    @Test
    void existingAssignCarerSendsAssignmentTokenOnBlockAndUncertainRollbackUnblock() throws Exception {
        UUID bookingId = UUID.randomUUID();
        stubEligibleCarerAndOpenBooking(bookingId, "OPEN");

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        // After /book, booking lookup returns BOOKED for carerId
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("assign-token")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-06-04T08:00:00Z",
                          "endTime": "2027-06-04T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "latitude": 51.5150,
                          "longitude": -0.1410,
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null,
                          "termsVersion": 0
                        }
                        """.formatted(bookingId, ORG_A, FAC_1)))
                .willSetStateTo("booked"));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("assign-token")
                .whenScenarioStateIs("booked")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-06-04T08:00:00Z",
                          "endTime": "2027-06-04T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "latitude": 51.5150,
                          "longitude": -0.1410,
                          "requiredQualifications": ["BLS"],
                          "status": "BOOKED",
                          "assignedCarerId": "%s",
                          "termsVersion": 0
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, carerId))));
        // Phase 2 block fails with 503 (uncertain) -> reconciler unblocks with the SAME X-Assignment-Token as :book
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse().withStatus(503)));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + managerJwt)
                        .header(IdempotencyKeys.HEADER_NAME, "tok-assign-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"%s\",\"carerId\":\"%s\"}".formatted(bookingId, carerId)))
                .andExpect(status().isServiceUnavailable());

        String expectedBookToken = "tok-assign-1:book";
        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(expectedBookToken)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + reconcilerToken))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(expectedBookToken)));
    }
}
