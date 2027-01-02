package com.healthcare.staffing.orchestration;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.healthcare.staffing.orchestration.security.OAuth2ServiceTokenProvider;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(BookingOrchestrationIntegrationTest.TestSecurityConfig.class)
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
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private OAuth2AuthorizedClientService authorizedClientService;

    @Autowired
    private TestJwtSupport jwtTestSupport;

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    private String adminUserJwt;
    private String m2mToken;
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
        adminUserJwt = jwtTestSupport.signUserJwt("synthetic-admin-sub", SanitasJwtClaims.ROLE_ORG_ADMIN);
        m2mToken = jwtTestSupport.signM2mJwt(
                OAuth2ServiceTokenProvider.PRINCIPAL_NAME,
                SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE);
        reconcilerToken = jwtTestSupport.signM2mJwt(
                OAuth2ServiceTokenProvider.RECONCILER_PRINCIPAL_NAME,
                SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE);
        stubOAuth2TokenEndpoint(m2mToken, reconcilerToken);
        // Default low-priority preflight stubs so individual tests only override when testing specific failures
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathMatching("/api/carers/[^/]+"))
                .atPriority(10)
                .willReturn(okJson("""
                        {
                          "id": "cccccccc-cccc-cccc-cccc-cccccccccccc",
                          "organisationId": "%s",
                          "firstName": "Synthetic",
                          "lastName": "Carer",
                          "location": "London",
                          "grade": "RN",
                          "qualifications": ["BLS"],
                          "visaStatus": "CITIZEN",
                          "maxTravelDistance": 50,
                          "status": "ACTIVE"
                        }
                        """.formatted(ORG_A))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathMatching("/api/carers/[^/]+/availability/blocks"))
                .atPriority(10)
                .willReturn(okJson("[]")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathMatching("/api/bookings/[^/]+"))
                .atPriority(10)
                .willReturn(okJson("""
                        {
                          "id": "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-01-15T08:00:00Z",
                          "endTime": "2027-01-15T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(ORG_A, FAC_1))));
    }

    private static String bearer(String token) {
        return SanitasJwtClaims.BEARER_PREFIX + token;
    }

    private void stubOAuth2TokenEndpoint(String orchestratorAccessToken, String reconcilerAccessToken) {
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .withRequestBody(containing("orchestrate"))
                .willReturn(okJson("""
                        {
                          "access_token": "%s",
                          "token_type": "Bearer",
                          "expires_in": 3600,
                          "scope": "%s"
                        }
                        """.formatted(orchestratorAccessToken, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .withRequestBody(containing("reconcile"))
                .willReturn(okJson("""
                        {
                          "access_token": "%s",
                          "token_type": "Bearer",
                          "expires_in": 3600,
                          "scope": "%s"
                        }
                        """.formatted(reconcilerAccessToken, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE))));
    }

    private void stubBookingLookup(UUID bookingId, UUID carerId, String startTime, String endTime) {
        stubBookingLookupWithState(bookingId, "BOOKED", carerId, startTime, endTime);
    }

    private void stubBookingLookupWithState(
            UUID bookingId, String postBookStatus, UUID postBookAssignedCarerId, String startTime, String endTime) {
        String scenario = "booking-lookup-" + bookingId;
        String assignedCarerJson = postBookAssignedCarerId == null ? "null" : "\"" + postBookAssignedCarerId + "\"";
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario(scenario)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POST_BOOK")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "%s",
                          "endTime": "%s",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, startTime, endTime))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario(scenario)
                .whenScenarioStateIs("POST_BOOK")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "%s",
                          "endTime": "%s",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "%s",
                          "assignedCarerId": %s
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, startTime, endTime, postBookStatus, assignedCarerJson))));
    }

    @Test
    void assignCarer_HappyPath_BooksShiftAndBlocksAvailability() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-15T08:00:00Z",
                  "endTime": "2027-01-15T16:00:00Z"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$.carerId").value(carerId.toString()));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(3, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-01-15T08:00:00Z")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-01-15T16:00:00Z")))
                .withRequestBody(notContaining("synthetic-admin")));
    }

    @Test
    void assignCarer_WithoutClientTimes_LoadsAuthoritativeBookingTimesAndBlocksAvailability() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-02-10T09:00:00Z", "2027-02-10T17:30:00Z");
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$.carerId").value(carerId.toString()));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(3, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-02-10T09:00:00Z")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-02-10T17:30:00Z")))
                .withRequestBody(notContaining("synthetic-admin")));
    }

    @Test
    void assignCarer_WithSpoofedClientTimes_IgnoresClientTimesAndUsesAuthoritativeBookingTimes() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-03-20T07:00:00Z", "2027-03-20T19:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        // Even an inverted legacy client time range is ignored in favor of authoritative booking times
        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-01T18:00:00Z",
                  "endTime": "2027-01-01T08:00:00Z"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(3, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.startTime", equalTo("2027-03-20T07:00:00Z")))
                .withRequestBody(matchingJsonPath("$.endTime", equalTo("2027-03-20T19:00:00Z")))
                .withRequestBody(notContaining("synthetic-admin")));
    }

    @Test
    void assignCarer_ValidationFailure_ReturnsProblemDetailWithFieldErrors() throws Exception {
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
                .andExpect(jsonPath("$.errors", hasSize(2)));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "%s"
                                }
                                """.formatted(UUID.randomUUID(), UUID.randomUUID(), "x".repeat(256))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(1)))
                .andExpect(jsonPath("$.errors[*].message", hasItem("bookedBy must be at most 255 characters")));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors", hasSize(3)));
    }

    @Test
    void assignCarer_BookingNotFound_ReturnsProblemDetailNotFound() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(CorrelationIds.HEADER_NAME, "corr-orch-404")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_NOT_FOUND))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail", containsString("Booking not found: " + bookingId)))
                .andExpect(jsonPath("$.correlationId").value("corr-orch-404"));

        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
    }

    @Test
    void assignCarer_BookingLookupServerErrorAfterBook_RollsBackBookingAndReturnsBadGateway() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("lookup-500-after-book")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("FAIL_POST_BOOK")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-01-15T08:00:00Z",
                          "endTime": "2027-01-15T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("lookup-500-after-book")
                .whenScenarioStateIs("FAIL_POST_BOOK")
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.detail", containsString("Failed to load booking")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(4, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_BookingLookupInvalidTimeRangeAfterBook_RollsBackBookingAndReturnsBadGateway() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("lookup-invalid-range-after-book")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("INVALID_RANGE")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-01-15T08:00:00Z",
                          "endTime": "2027-01-15T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("lookup-invalid-range-after-book")
                .whenScenarioStateIs("INVALID_RANGE")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-01-15T16:00:00Z",
                          "endTime": "2027-01-15T08:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, carerId))));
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.detail", containsString("invalid shift time range")));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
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
                .inScenario("lookup-and-rollback-fail")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("FAIL_POST_BOOK")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-01-15T08:00:00Z",
                          "endTime": "2027-01-15T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("lookup-and-rollback-fail")
                .whenScenarioStateIs("FAIL_POST_BOOK")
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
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
                  "startTime": "2027-01-15T08:00:00Z",
                  "endTime": "2027-01-15T16:00:00Z"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail", containsString("overlapping availability blocks")))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_CompensationAlsoFails_SurfacesUnknownOutcomeProblemDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serverError().withBody("Availability store error")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(aResponse().withStatus(404).withBody("No availability block exists")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(serverError().withBody("Booking service unavailable")));

        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin",
                  "startTime": "2027-01-15T08:00:00Z",
                  "endTime": "2027-01-15T16:00:00Z"
                }
                """.formatted(bookingId, carerId);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.title").value("Manual Intervention Required"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                .andExpect(jsonPath("$.detail").value("Carer assignment failed and rollback failed. Manual intervention required."));

        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock")));
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_OpenForwardCircuitBreaker_ReturnsServiceUnavailableAndDoesNotBlockPulloutCompensation() throws Exception {
        // With maxAttempts=3, 1 failed forward booking records 3 CB failures. Adding 2 successful
        // forward bookings reaches minimumNumberOfCalls=5 with 60% failure rate (> 50% threshold),
        // opening the forward 'booking-service' breaker right after the second success; when Phase 2
        // then fails with 409, post-book lookup and pullout compensation must still execute.
        UUID failedBookingId = UUID.randomUUID();
        UUID failedCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + failedBookingId + "/book"))
                .willReturn(serverError().withBody("Booking store error")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + failedBookingId + "/pullout"))
                .willReturn(aResponse().withStatus(409).withBody("Booking is not BOOKED")));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(failedBookingId, failedCarerId)))
                .andExpect(status().isBadGateway());
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + failedBookingId + "/book")));

        UUID okBookingId = UUID.randomUUID();
        UUID okCarerId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + okBookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(okBookingId, okCarerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + okCarerId + "/availability/block"))
                .willReturn(noContent()));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
        stubBookingLookup(compensatedBookingId, compensatedCarerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + compensatedCarerId + "/availability/block"))
                .willReturn(aResponse().withStatus(409).withBody("Overlapping block")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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

        assertEquals(CircuitBreaker.State.OPEN,
                circuitBreakerRegistry.circuitBreaker("booking-service").getState());
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + compensatedBookingId)));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + compensatedBookingId + "/pullout")));

        // Next forward call hits the open circuit breaker and returns 503 Service Unavailable without hitting WireMock
        UUID blockedBookingId = UUID.randomUUID();
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(blockedBookingId, UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + blockedBookingId + "/book")));
    }

    @Test
    void assignCarer_PropagatesCorrelationIdAndScrubsPiiFromLogsAndErrorResponses(CapturedOutput output) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String correlationId = "corr-phase1-rm30-check";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-01-15T08:00:00Z", "2027-01-15T16:00:00Z");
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId))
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
        stubBookingLookupWithState(bookingId, "CANCELLED", null, "2027-03-20T07:00:00Z", "2027-03-20T19:00:00Z");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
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
        stubBookingLookupWithState(bookingId, "BOOKED", otherCarerId, "2027-03-20T07:00:00Z", "2027-03-20T19:00:00Z");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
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
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarer_Transient503OnBookAndBlock_RetriesWithSameIdempotencyKeyAndSucceeds() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "client-retry-503-key";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .inScenario("book-503-retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("ATTEMPT_2")
                .willReturn(serviceUnavailable().withBody("Temporary booking outage")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .inScenario("book-503-retry")
                .whenScenarioStateIs("ATTEMPT_2")
                .willSetStateTo("ATTEMPT_3")
                .willReturn(serviceUnavailable().withBody("Temporary booking outage")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .inScenario("book-503-retry")
                .whenScenarioStateIs("ATTEMPT_3")
                .willReturn(noContent()));

        stubBookingLookup(bookingId, carerId, "2027-04-10T08:00:00Z", "2027-04-10T16:00:00Z");

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .inScenario("block-503-retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("ATTEMPT_2")
                .willReturn(serviceUnavailable().withBody("Temporary carer outage")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .inScenario("block-503-retry")
                .whenScenarioStateIs("ATTEMPT_2")
                .willSetStateTo("ATTEMPT_3")
                .willReturn(serviceUnavailable().withBody("Temporary carer outage")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .inScenario("block-503-retry")
                .whenScenarioStateIs("ATTEMPT_3")
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":book")));
        wireMock.verify(3, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":block")));
    }

    @Test
    void assignCarer_TimeoutOnFirstAttempt_RetriesWithSameIdempotencyKeyAndSucceeds() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "client-timeout-retry-key";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .inScenario("book-timeout-retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("ATTEMPT_2")
                .willReturn(noContent().withFixedDelay(800)));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .inScenario("book-timeout-retry")
                .whenScenarioStateIs("ATTEMPT_2")
                .willReturn(noContent()));

        stubBookingLookup(bookingId, carerId, "2027-04-11T08:00:00Z", "2027-04-11T16:00:00Z");

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .inScenario("block-timeout-retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("ATTEMPT_2")
                .willReturn(noContent().withFixedDelay(800)));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .inScenario("block-timeout-retry")
                .whenScenarioStateIs("ATTEMPT_2")
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":book")));
        wireMock.verify(2, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":block")));
    }

    @Test
    void assignCarer_Business4xxRejections_AreNeverRetriedAndNeverTripCircuitBreakers() throws Exception {
        for (int i = 0; i < 6; i++) {
            UUID bookingId = UUID.randomUUID();
            UUID carerId = UUID.randomUUID();
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                    .willReturn(aResponse()
                            .withStatus(409)
                            .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                            .withBody("{\"status\":409,\"detail\":\"Booking is already booked\"}")));

            mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "bookingId": "%s",
                                      "carerId": "%s",
                                      "bookedBy": "synthetic-admin"
                                    }
                                    """.formatted(bookingId, carerId)))
                    .andExpect(status().isConflict());

            wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        }

        CircuitBreaker bookingBreaker = circuitBreakerRegistry.circuitBreaker("booking-service");
        assertEquals(CircuitBreaker.State.CLOSED, bookingBreaker.getState());
        assertEquals(0, bookingBreaker.getMetrics().getNumberOfFailedCalls());

        for (int i = 0; i < 6; i++) {
            UUID bookingId = UUID.randomUUID();
            UUID carerId = UUID.randomUUID();
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                    .willReturn(noContent()));
            stubBookingLookup(bookingId, carerId, "2027-04-12T08:00:00Z", "2027-04-12T16:00:00Z");
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                    .willReturn(aResponse()
                            .withStatus(409)
                            .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                            .withBody("{\"status\":409,\"detail\":\"Carer has overlapping availability blocks\"}")));
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                    .willReturn(noContent()));

            mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "bookingId": "%s",
                                      "carerId": "%s",
                                      "bookedBy": "synthetic-admin"
                                    }
                                    """.formatted(bookingId, carerId)))
                    .andExpect(status().isConflict());

            wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
            wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock")));
            wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
        }

        CircuitBreaker carerBreaker = circuitBreakerRegistry.circuitBreaker("carer-service");
        assertEquals(CircuitBreaker.State.CLOSED, carerBreaker.getState());
        assertEquals(0, carerBreaker.getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void assignCarer_RepeatedServerErrors_OpenCircuitBreakerAndOpenBreakerIsNotRetried() throws Exception {
        // Request 1: 3 retryable 500 attempts -> 3 CB failures (still below minimumNumberOfCalls=5);
        // cleanup pullout returns 409 confirming the booking was never committed under our token.
        UUID booking1 = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + booking1 + "/book"))
                .willReturn(serverError().withBody("Booking DB down")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + booking1 + "/pullout"))
                .willReturn(aResponse().withStatus(409).withBody("Booking is not BOOKED")));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(booking1, UUID.randomUUID())))
                .andExpect(status().isBadGateway());
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + booking1 + "/book")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + booking1 + "/pullout")));

        // Request 2: attempts 1 and 2 reach 5 failures -> CB opens; attempt 3 hits open CB fallback -> 503
        UUID booking2 = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + booking2 + "/book"))
                .willReturn(serverError().withBody("Booking DB down")));
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(booking2, UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable());
        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/bookings/" + booking2 + "/book")));

        CircuitBreaker bookingBreaker = circuitBreakerRegistry.circuitBreaker("booking-service");
        assertEquals(CircuitBreaker.State.OPEN, bookingBreaker.getState());
        long notPermittedBefore = bookingBreaker.getMetrics().getNumberOfNotPermittedCalls();

        // Request 3: open CB fails fast on attempt 1 with 0 WireMock calls and exactly 1 not-permitted call
        UUID booking3 = UUID.randomUUID();
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(booking3, UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));

        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + booking3 + "/book")));
        assertEquals(notPermittedBefore + 1, bookingBreaker.getMetrics().getNumberOfNotPermittedCalls());
    }

    @Test
    void assignCarer_Phase2RetryableFailure_ReconcilesUnblock404ThenCompensatesWithAssignmentToken() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "assign-cleanup-ok";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-04-15T08:00:00Z", "2027-04-15T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serviceUnavailable().withBody("Carer service unavailable")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(aResponse().withStatus(404).withBody("Availability block not found")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":book")));
        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":block")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":rollback-unblock")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":rollback-pullout"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(clientKey + ":book")));
    }

    @Test
    void assignCarer_Phase2RetryableFailureAndCleanupUnblockFails_SurfacesUnknownOutcome() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "assign-cleanup-fail";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-04-16T08:00:00Z", "2027-04-16T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(serviceUnavailable().withBody("Carer service unavailable")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(serviceUnavailable().withBody("Carer service still unavailable")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.title").value("Manual Intervention Required"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                .andExpect(jsonPath("$.detail").value(
                        "Carer availability block outcome is unknown and cleanup failed. Manual intervention required."));

        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":block")));
        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":rollback-unblock")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarerAndRemoveCarer_InvalidIdempotencyKey_ReturnsBadRequestProblemDetail() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, "invalid key!")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Carer unavailable",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        wireMock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void removeCarer_WithIdempotencyKey_PropagatesDerivedKeysOnSuccessAndRollback() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String happyKey = "remove-happy-1";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, happyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Shift reassigned",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(happyKey + ":pullout"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, absent()));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(happyKey + ":unblock")));

        UUID rollbackBookingId = UUID.randomUUID();
        UUID rollbackCarerId = UUID.randomUUID();
        String rollbackKey = "remove-rollback-1";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + rollbackBookingId + "/pullout"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + rollbackCarerId + "/availability/unblock"))
                .willReturn(aResponse()
                        .withStatus(409)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Availability block locked\"}")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + rollbackBookingId + "/book"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, rollbackKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Shift reassigned",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(rollbackBookingId, rollbackCarerId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + rollbackBookingId + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(rollbackKey + ":pullout")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + rollbackCarerId + "/availability/unblock"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(rollbackKey + ":unblock")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + rollbackBookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(rollbackKey + ":rollback-book")));
    }

    @Test
    void assignCarer_Phase1TimesOutAfterRetries_PerformsTokenizedCleanupAndSurfacesUnknownWhenCleanupFails() throws Exception {
        // Case A: /book times out x3, tokenized cleanup /pullout succeeds (204) -> clean 503 failure
        UUID bookingA = UUID.randomUUID();
        UUID carerA = UUID.randomUUID();
        String keyA = "phase1-timeout-cleaned";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingA + "/book"))
                .willReturn(noContent().withFixedDelay(800)));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingA + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, keyA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingA, carerA)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + bookingA + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(keyA + ":book")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingA + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(keyA + ":rollback-pullout"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(keyA + ":book")));

        // Reset breaker before Case B so /book runs all 3 retryable attempts
        circuitBreakerRegistry.circuitBreaker("booking-service").reset();

        // Case B: /book times out x3 AND tokenized cleanup /pullout also fails (503 x3) -> 500 outcome=UNKNOWN
        UUID bookingB = UUID.randomUUID();
        UUID carerB = UUID.randomUUID();
        String keyB = "phase1-timeout-unknown";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingB + "/book"))
                .willReturn(noContent().withFixedDelay(800)));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingB + "/pullout"))
                .willReturn(serviceUnavailable().withBody("Booking service unavailable")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, keyB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingB, carerB)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + bookingB + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(keyB + ":rollback-pullout"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(keyB + ":book")));
    }

    @Test
    void removeCarer_Unblock404SucceedsWithoutRebookingAndUncertainFailuresSurfaceUnknownOutcome() throws Exception {
        // Case 1: Unblock returns 404 (block already absent) -> 200 OK, NO re-book rollback
        UUID booking404 = UUID.randomUUID();
        UUID carer404 = UUID.randomUUID();
        String key404 = "remove-unblock-404";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + booking404 + "/pullout"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carer404 + "/availability/unblock"))
                .willReturn(aResponse().withStatus(404).withBody("No availability block found")));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, key404)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Carer sick",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(booking404, carer404)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + booking404 + "/pullout")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carer404 + "/availability/unblock")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + booking404 + "/book")));

        // Case 2: Phase 2 unblock fails with uncertain 503 x3 -> 500 outcome=UNKNOWN, NO blind re-book
        UUID bookingUnblock503 = UUID.randomUUID();
        UUID carerUnblock503 = UUID.randomUUID();
        String keyUnblock503 = "remove-unblock-503";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingUnblock503 + "/pullout"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerUnblock503 + "/availability/unblock"))
                .willReturn(serviceUnavailable().withBody("Carer service timeout")));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, keyUnblock503)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Carer sick",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingUnblock503, carerUnblock503)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        wireMock.verify(3, putRequestedFor(urlEqualTo("/api/carers/" + carerUnblock503 + "/availability/unblock")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingUnblock503 + "/book")));

        // Case 3: Phase 1 pullout fails with uncertain 503 x3 -> 500 outcome=UNKNOWN, 0 unblock/book calls
        UUID bookingPullout503 = UUID.randomUUID();
        UUID carerPullout503 = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingPullout503 + "/pullout"))
                .willReturn(serviceUnavailable().withBody("Booking service unavailable")));

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Carer sick",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingPullout503, carerPullout503)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/bookings/" + bookingPullout503 + "/pullout")));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerPullout503 + "/availability/unblock")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingPullout503 + "/book")));
    }

    @Test
    void assignCarer_IdempotencyKeyLengthBoundary_Accepts96CharsAndRejects97Chars() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String maxRootKey = "a".repeat(IdempotencyKeys.MAX_CLIENT_KEY_LENGTH);

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-04-20T08:00:00Z", "2027-04-20T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, maxRootKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(maxRootKey + ":book")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(maxRootKey + ":block")));

        // 97-char client key is rejected with 400 Bad Request
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, "a".repeat(IdempotencyKeys.MAX_CLIENT_KEY_LENGTH + 1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void assignCarer_ReusingClientIdempotencyKeyAfterCompensation_ReturnsConflictPerSingleUseContract() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "single-use-after-comp";

        // Attempt 1: preflight sees OPEN, /book commits, post-book lookup sees BOOKED, Phase 2 /block rejects 409,
        // rollback /pullout reverts booking to OPEN.
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("reuse-key-after-comp")
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("ATTEMPT1_BOOKED")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-04-21T08:00:00Z",
                          "endTime": "2027-04-21T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("reuse-key-after-comp")
                .whenScenarioStateIs("ATTEMPT1_BOOKED")
                .willSetStateTo("AFTER_COMPENSATION")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-04-21T08:00:00Z",
                          "endTime": "2027-04-21T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, carerId))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .inScenario("reuse-key-after-comp")
                .whenScenarioStateIs("AFTER_COMPENSATION")
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-04-21T08:00:00Z",
                          "endTime": "2027-04-21T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse().withStatus(409).withBody("Carer has overlapping availability blocks")));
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
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict());

        // Attempt 2 reusing the same key: /book replays 204 without re-booking, Phase 1b observes OPEN -> 409 Conflict
        // without calling /block or /pullout again (caller must issue a fresh Idempotency-Key after compensation).
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409));

        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":book")));
        wireMock.verify(4, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId)));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
    }

    @Test
    void assignCarerAndRemoveCarer_Unauthenticated_ReturnsUnauthorizedProblemDetailWithoutDownstreamCalls()
            throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Shift reassigned",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        wireMock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void assignCarerAndRemoveCarer_UnauthorizedVerifierRole_ReturnsForbiddenProblemDetailWithoutDownstreamCalls()
            throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String verifierJwt = jwtTestSupport.signUserJwt("synthetic-verifier-sub", SanitasJwtClaims.ROLE_VERIFIER);

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(verifierJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-verifier"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(verifierJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Shift reassigned",
                                  "pulloutBy": "synthetic-verifier"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        wireMock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void assignCarer_ExpiredOrTamperedJwt_ReturnsUnauthorizedProblemDetailWithoutDownstreamCalls() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String payload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "bookedBy": "synthetic-admin"
                }
                """.formatted(bookingId, carerId);

        String expiredJwt = jwtTestSupport.signExpiredUserJwt("synthetic-expired-sub", SanitasJwtClaims.ROLE_ORG_ADMIN);
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(expiredJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        // Flip the first character of the RS256 signature segment so decoded signature bytes always change
        int lastDot = adminUserJwt.lastIndexOf('.');
        char firstSigChar = adminUserJwt.charAt(lastDot + 1);
        char tamperedSigChar = firstSigChar == 'A' ? 'B' : 'A';
        String tamperedJwt = adminUserJwt.substring(0, lastDot + 1)
                + tamperedSigChar
                + adminUserJwt.substring(lastDot + 2);
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(tamperedJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        String untrustedKeyJwt = jwtTestSupport.signUntrustedUserJwt(
                "synthetic-untrusted-sub", SanitasJwtClaims.ROLE_ORG_ADMIN);
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(untrustedKeyJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        wireMock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void assignCarer_AuthorizedCall_ForwardsDualJwtOnDownstreamAndRollbackCachesM2mTokenAndNeverLogsTokens(
            CapturedOutput output) throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String facilityManagerJwt = jwtTestSupport.signUserJwt(
                "synthetic-manager-sub", SanitasJwtClaims.ROLE_FACILITY_MANAGER);

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-05-01T08:00:00Z", "2027-05-01T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse()
                        .withStatus(409)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Carer has overlapping availability blocks\"}")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(facilityManagerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-manager"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT));

        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/carers/" + carerId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(facilityManagerJwt)))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(facilityManagerJwt)))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo(bearer(m2mToken))));
        wireMock.verify(2, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(facilityManagerJwt)))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo(bearer(m2mToken))));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(facilityManagerJwt)))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo(bearer(m2mToken))));
        // Rollback compensation authenticates with system reconciler M2M credentials (internal:reconcile)
        // rather than forwarding the user JWT (PF-34 / #26)
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(reconcilerToken)))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));

        // Orchestrator M2M token cached across forward calls (1 call) + reconciler M2M token (1 call) = 2 calls
        wireMock.verify(2, postRequestedFor(urlEqualTo("/oauth2/token")));

        // Raw user JWT, orchestrator M2M JWT, and reconciler M2M JWT must never appear in logs
        String logs = output.getAll();
        assertFalse(logs.contains(facilityManagerJwt));
        assertFalse(logs.contains(m2mToken));
        assertFalse(logs.contains(reconcilerToken));
    }

    @Test
    void healthEndpoints_ArePublicWhileActuatorRequiresOrgAdminAndCarerRoleCanOrchestrate() throws Exception {
        mockMvc.perform(get("/api/booking-orchestration/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED));

        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String carerJwt = jwtTestSupport.signUserJwt(
                "synthetic-carer-sub", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);
        mockMvc.perform(get("/actuator/info")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        mockMvc.perform(get("/actuator/info")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt)))
                .andExpect(status().isOk());

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-05-02T08:00:00Z", "2027-05-02T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(noContent()));

        // Direct CARER assign-carer without invitation-service M2M token is blocked with 403 Forbidden (Phase 2 / Q-09)
        String assignPayload = """
                {
                  "bookingId": "%s",
                  "carerId": "%s"
                }
                """.formatted(bookingId, carerId);
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(assignPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.detail").value("Carers can only be assigned through an accepted invitation"));

        // Wrong service scope (internal:orchestrate instead of internal:invitation-assign) is also rejected
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, bearer(m2mToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(assignPayload))
                .andExpect(status().isForbidden());

        // Forwarded by invitation-service via Dual-JWT (internal:invitation-assign) succeeds for self
        String invitationM2mToken = jwtTestSupport.signM2mJwt(
                "invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN);
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, bearer(invitationM2mToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(assignPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(carerJwt)))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo(bearer(m2mToken))));
        // One orchestrator token, plus one reconciler token for the carer's booking reads
        wireMock.verify(2, postRequestedFor(urlEqualTo("/oauth2/token")));

        // Direct CARER self-pullout on remove-carer remains allowed (Q-08)
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/unblock"))
                .willReturn(noContent()));
        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Personal emergency"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    void carerTargetingAnotherCarerOrMissingTenancyClaimsReturns403WithoutDownstreamCalls() throws Exception {
        UUID ownCarerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        String carerJwt = jwtTestSupport.signUserJwt(
                "synthetic-carer-sub", ORG_A, List.of(), ownCarerId, SanitasJwtClaims.ROLE_CARER);
        String unscopedAdminJwt = jwtTestSupport.signUserJwt(
                "unscoped-admin-sub", null, List.of(), null, SanitasJwtClaims.ROLE_ORG_ADMIN);
        String fmMissingFacilitiesJwt = jwtTestSupport.signUserJwt(
                "unscoped-fm-sub", ORG_A, List.of(), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);

        // CARER cannot assign another carerId
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + otherCarerId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        // CARER cannot remove another carerId
        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + otherCarerId + "\",\"pulloutReason\":\"Sick\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        // Missing org_id fails closed
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(unscopedAdminJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + ownCarerId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        // Facility manager missing facility_ids fails closed
        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(fmMissingFacilitiesJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + ownCarerId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        wireMock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void downstreamForbiddenPropagatesAs403AndDoesNotTripCircuitBreaker() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(aResponse()
                        .withStatus(403)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"type\":\"urn:sanitas:error:forbidden\",\"status\":403,\"detail\":\"Caller is not authorised for this booking's facility\"}")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + carerId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        assertEquals(0, circuitBreakerRegistry.circuitBreaker("booking-service").getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void assignCarer_ForeignOrgOrMissingCarer_FailsPreflightBeforeBookingWithoutTrippingCircuitBreaker() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID foreignCarerId = UUID.randomUUID();
        UUID missingCarerId = UUID.randomUUID();

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + foreignCarerId))
                .atPriority(1)
                .willReturn(aResponse()
                        .withStatus(403)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"type\":\"urn:sanitas:error:forbidden\",\"status\":403,\"detail\":\"Caller is not authorised for this organisation\"}")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + missingCarerId))
                .atPriority(1)
                .willReturn(aResponse()
                        .withStatus(404)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"type\":\"urn:sanitas:error:not-found\",\"status\":404,\"detail\":\"Carer not found\"}")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + foreignCarerId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + missingCarerId + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_NOT_FOUND))
                .andExpect(jsonPath("$.status").value(404));

        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/carers/" + foreignCarerId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(adminUserJwt))));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/carers/" + missingCarerId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(adminUserJwt))));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        assertEquals(0, circuitBreakerRegistry.circuitBreaker("carer-service").getMetrics().getNumberOfFailedCalls());
        assertEquals(0, circuitBreakerRegistry.circuitBreaker("booking-service").getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void m2mTokenAcquisitionFailure_Returns503WithoutUnknownOutcomeOrRetriesOrCircuitBreakerFailures() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // Simulate identity provider outage before any downstream request is sent
        // Use HTTP 500 so Apache HttpClient does not perform its own built-in 1s 503 retry,
        // proving Resilience4j performs zero retries (exact count 1 per request).
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .willReturn(serverError().withBody("IdP unavailable")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, "idp-outage-assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.outcome").doesNotExist());

        mockMvc.perform(post("/api/booking-orchestration/remove-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, "idp-outage-remove")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "pulloutReason": "Shift cancelled",
                                  "pulloutBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.outcome").doesNotExist());

        // Zero retries per call (1 token attempt per orchestration call), zero downstream calls, zero CB failures
        wireMock.verify(2, postRequestedFor(urlEqualTo("/oauth2/token")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout")));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/block")));
        wireMock.verify(0, putRequestedFor(urlEqualTo("/api/carers/" + carerId + "/availability/unblock")));

        CircuitBreaker bookingCb = circuitBreakerRegistry.circuitBreaker("booking-service");
        CircuitBreaker carerCb = circuitBreakerRegistry.circuitBreaker("carer-service");
        org.junit.jupiter.api.Assertions.assertEquals(0, bookingCb.getMetrics().getNumberOfFailedCalls());
        org.junit.jupiter.api.Assertions.assertEquals(0, carerCb.getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void assignCarer_CompensationReceives401OnExpiredUserJwt_SurfacesUnknownOutcome() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "expired-user-jwt-compensation";

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/book"))
                .willReturn(noContent()));
        stubBookingLookup(bookingId, carerId, "2027-05-03T08:00:00Z", "2027-05-03T16:00:00Z");
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/" + carerId + "/availability/block"))
                .willReturn(aResponse()
                        .withStatus(409)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Overlapping availability block\"}")));
        // Simulate reconciler credential rejected with 401 before compensating pullout runs
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .willReturn(aResponse()
                        .withStatus(401)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"type\":\"urn:sanitas:error:unauthorized\",\"status\":401,\"detail\":\"Authentication is required to access this resource\"}")));

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .header(IdempotencyKeys.HEADER_NAME, clientKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "bookedBy": "synthetic-admin"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_ROLLBACK_FAILED))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/pullout"))
                .withHeader(IdempotencyKeys.HEADER_NAME, equalTo(clientKey + ":rollback-pullout"))
                .withHeader(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, equalTo(clientKey + ":book")));
    }

    @Test
    void assignCarer_HardEligibilityAndOverlapViolationsReturnReasonCodedConflictBeforeBooking() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // Carer has wrong grade (HCA vs RN) -> 409 CARER_NOT_ELIGIBLE with zero calls to /book
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "grade": "HCA",
                          "qualifications": ["BLS"],
                          "location": "London",
                          "visaStatus": "CITIZEN",
                          "maxTravelDistance": 50,
                          "status": "ACTIVE"
                        }
                        """.formatted(carerId, ORG_A))));
        stubBookingLookup(bookingId, carerId, "2027-05-05T08:00:00Z", "2027-05-05T16:00:00Z");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"carerId\":\"" + carerId + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.reasonCode").value("CARER_NOT_ELIGIBLE"));

        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/book")));

        // Eligible carer with overlapping availability block -> 409 CARER_UNAVAILABLE_OVERLAP before /book
        UUID bookingId2 = UUID.randomUUID();
        UUID carerId2 = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId2 + "/availability/blocks"))
                .willReturn(okJson("""
                        [
                          {
                            "id": "%s",
                            "carerId": "%s",
                            "bookingId": "%s",
                            "startTime": "2027-05-06T12:00:00Z",
                            "endTime": "2027-05-06T20:00:00Z"
                          }
                        ]
                        """.formatted(UUID.randomUUID(), carerId2, UUID.randomUUID()))));
        stubBookingLookup(bookingId2, carerId2, "2027-05-06T08:00:00Z", "2027-05-06T16:00:00Z");

        mockMvc.perform(post("/api/booking-orchestration/assign-carer")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId2 + "\",\"carerId\":\"" + carerId2 + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value("CARER_UNAVAILABLE_OVERLAP"));

        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId2 + "/book")));
    }

    @Test
    void cancelBooking_CancelsBookedShiftAndReleasesCarerBlockAndEnforcesRoleAndTimesheetReasonCode() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // CARER role cannot call cancel-booking -> 403 Forbidden
        String carerJwt = jwtTestSupport.signUserJwt(
                "synthetic-carer-sub", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);
        mockMvc.perform(post("/api/booking-orchestration/cancel-booking")
                        .header(HttpHeaders.AUTHORIZATION, bearer(carerJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"cancellationReason\":\"Not allowed\"}"))
                .andExpect(status().isForbidden());

        // BOOKED shift cancellation releases carer availability block via reconciler token
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-10T08:00:00Z",
                          "endTime": "2027-05-10T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(bookingId, ORG_A, FAC_1, carerId))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + bookingId + "/cancel"))
                .willReturn(okJson("{\"id\":\"" + bookingId + "\",\"status\":\"CANCELLED\"}")));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/carers/availability/release"))
                .willReturn(okJson("{\"releasedCarerIds\":[\"" + carerId + "\"]}")));

        mockMvc.perform(post("/api/booking-orchestration/cancel-booking")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + bookingId + "\",\"cancellationReason\":\"Ward closed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.releasedCarerId").value(carerId.toString()));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/bookings/" + bookingId + "/cancel")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/availability/release"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(bearer(reconcilerToken)))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString()))));

        // Downstream 409 TIMESHEET_ALREADY_SUBMITTED propagates cleanly without unblocking
        UUID timesheetBookingId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + timesheetBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-11T08:00:00Z",
                          "endTime": "2027-05-11T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 35.00,
                          "location": "London",
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(timesheetBookingId, ORG_A, FAC_1, carerId))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/bookings/" + timesheetBookingId + "/cancel"))
                .willReturn(aResponse()
                        .withStatus(409)
                        .withHeader("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Worked hours already submitted\",\"reasonCode\":\"TIMESHEET_ALREADY_SUBMITTED\"}")));

        mockMvc.perform(post("/api/booking-orchestration/cancel-booking")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminUserJwt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + timesheetBookingId + "\",\"cancellationReason\":\"Too late\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value("TIMESHEET_ALREADY_SUBMITTED"));

        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/carers/availability/release")));
    }

    @TestConfiguration
    static class TestSecurityConfig {

        @Bean
        TestJwtSupport testJwtSupport() {
            return new TestJwtSupport();
        }

        @Bean
        @Primary
        JwtDecoder testJwtDecoder(TestJwtSupport testJwtSupport) {
            return NimbusJwtDecoder.withPublicKey(testJwtSupport.publicKey()).build();
        }
    }

    static final class TestJwtSupport {
        private static final String TEST_ISSUER = "http://127.0.0.1:8009";
        private static final String KEY_ID = "test-orchestration-rsa-key";

        private final RSAPublicKey publicKey;
        private final JwtEncoder trustedEncoder;
        private final JwtEncoder untrustedEncoder;

        TestJwtSupport() {
            KeyPair trustedKeyPair = generateRsaKeyPair();
            KeyPair untrustedKeyPair = generateRsaKeyPair();
            this.publicKey = (RSAPublicKey) trustedKeyPair.getPublic();
            this.trustedEncoder = buildEncoder(trustedKeyPair, KEY_ID);
            this.untrustedEncoder = buildEncoder(untrustedKeyPair, "untrusted-rsa-key");
        }

        RSAPublicKey publicKey() {
            return publicKey;
        }

        String signUserJwt(String subject, String... roles) {
            Instant now = Instant.now();
            List<UUID> defaultFacilities = java.util.Arrays.asList(roles).contains(SanitasJwtClaims.ROLE_FACILITY_MANAGER)
                    ? List.of(FAC_1)
                    : List.of();
            return encodeUserJwt(trustedEncoder, KEY_ID, subject, now, now.plusSeconds(3600),
                    ORG_A, defaultFacilities, null, roles);
        }

        String signUserJwt(String subject, UUID orgId, List<UUID> facilityIds, UUID carerId, String... roles) {
            Instant now = Instant.now();
            return encodeUserJwt(trustedEncoder, KEY_ID, subject, now, now.plusSeconds(3600),
                    orgId, facilityIds, carerId, roles);
        }

        String signExpiredUserJwt(String subject, String... roles) {
            Instant now = Instant.now();
            return encodeUserJwt(trustedEncoder, KEY_ID, subject, now.minusSeconds(600), now.minusSeconds(300),
                    ORG_A, List.of(), null, roles);
        }

        String signUntrustedUserJwt(String subject, String... roles) {
            Instant now = Instant.now();
            return encodeUserJwt(untrustedEncoder, "untrusted-rsa-key", subject, now, now.plusSeconds(3600),
                    ORG_A, List.of(), null, roles);
        }

        String signM2mJwt(String clientId, String scope) {
            Instant now = Instant.now();
            JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(KEY_ID).build();
            JwtClaimsSet claims = JwtClaimsSet.builder()
                    .issuer(TEST_ISSUER)
                    .subject(clientId)
                    .issuedAt(now)
                    .expiresAt(now.plusSeconds(3600))
                    .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, clientId)
                    .claim(SanitasJwtClaims.CLAIM_SCOPE, scope)
                    .build();
            return trustedEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        }

        private static String encodeUserJwt(
                JwtEncoder encoder,
                String keyId,
                String subject,
                Instant issuedAt,
                Instant expiresAt,
                UUID orgId,
                List<UUID> facilityIds,
                UUID carerId,
                String... roles) {
            JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
            JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                    .issuer(TEST_ISSUER)
                    .subject(subject)
                    .issuedAt(issuedAt)
                    .expiresAt(expiresAt)
                    .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(roles));
            if (orgId != null) {
                claimsBuilder.claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString());
            }
            if (facilityIds != null && !facilityIds.isEmpty()) {
                claimsBuilder.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS,
                        facilityIds.stream().map(UUID::toString).toList());
            }
            if (carerId != null) {
                claimsBuilder.claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString());
            }
            return encoder.encode(JwtEncoderParameters.from(header, claimsBuilder.build())).getTokenValue();
        }

        private static KeyPair generateRsaKeyPair() {
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                return generator.generateKeyPair();
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("RSA algorithm unavailable", e);
            }
        }

        private static JwtEncoder buildEncoder(KeyPair keyPair, String keyId) {
            RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                    .privateKey((RSAPrivateKey) keyPair.getPrivate())
                    .keyID(keyId)
                    .build();
            JWKSource<SecurityContext> jwkSource = new ImmutableJWKSet<>(new JWKSet(rsaKey));
            return new NimbusJwtEncoder(jwkSource);
        }
    }
}
