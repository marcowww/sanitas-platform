package com.healthcare.staffing.invitation;

import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ServeEventListener;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.eventhandler.BookingEventConsumer;
import com.healthcare.staffing.invitation.repository.InvitationIdempotencyRecordRepository;
import com.healthcare.staffing.invitation.repository.InvitationRepository;
import com.healthcare.staffing.invitation.service.InvitationService;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.invitation.InvitationAccepted;
import com.healthcare.staffing.shared.events.invitation.InvitationDeclined;
import com.healthcare.staffing.shared.events.invitation.InvitationExpired;
import com.healthcare.staffing.shared.events.invitation.InvitationSuperseded;
import com.healthcare.staffing.shared.events.invitation.InvitationWithdrawn;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(InvitationServiceWireMockIntegrationTest.TestConfig.class)
class InvitationServiceWireMockIntegrationTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final Instant FIXED_NOW = Instant.parse("2027-05-01T08:00:00Z");

    private static volatile java.util.function.Consumer<ServeEvent> onAssignCarerRequest;
    private static volatile java.util.function.Consumer<ServeEvent> onAcquireLockRequest;

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig()
                    .dynamicPort()
                    .extensions(new ServeEventListener() {
                        @Override
                        public String getName() {
                            return "assign-carer-hook";
                        }

                        @Override
                        public void beforeResponseSent(ServeEvent serveEvent, Parameters parameters) {
                            java.util.function.Consumer<ServeEvent> assignHook = onAssignCarerRequest;
                            if (assignHook != null
                                    && "/api/booking-orchestration/assign-carer".equals(serveEvent.getRequest().getUrl())) {
                                assignHook.accept(serveEvent);
                            }
                            java.util.function.Consumer<ServeEvent> lockHook = onAcquireLockRequest;
                            if (lockHook != null
                                    && serveEvent.getRequest().getMethod().getName().equals("PUT")
                                    && serveEvent.getRequest().getUrl().startsWith("/api/invitation-locks/")) {
                                lockHook.accept(serveEvent);
                            }
                        }
                    }))
            .build();

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:invitation_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/vendor/h2");
        registry.add("services.booking-service.base-url", () -> wireMock.baseUrl());
        registry.add("services.carer-service.base-url", () -> wireMock.baseUrl());
        registry.add("services.orchestration-service.base-url", () -> wireMock.baseUrl());
        registry.add("spring.security.oauth2.client.provider.sanitas-oidc.token-uri",
                () -> wireMock.baseUrl() + "/oauth2/token");
        registry.add("spring.kafka.listener.auto-startup", () -> "false");
        registry.add("sanitas.invitations.expiry-job.enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvitationRepository invitationRepository;

    @Autowired
    private InvitationIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private InvitationService invitationService;

    @Autowired
    private BookingEventConsumer bookingEventConsumer;

    @Autowired
    private OAuth2AuthorizedClientService authorizedClientService;

    @Autowired
    private TestJwtHelper jwtHelper;

    @MockitoBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    @BeforeEach
    void resetState() {
        onAssignCarerRequest = null;
        onAcquireLockRequest = null;
        wireMock.resetAll();
        reset(kafkaTemplate);
        authorizedClientService.removeAuthorizedClient("invitation-assign-m2m", "invitation-service");
        authorizedClientService.removeAuthorizedClient("invitation-lock-m2m", "invitation-service");
        idempotencyRecordRepository.deleteAll();
        invitationRepository.deleteAll();
    }

    private void stubOAuth2Tokens(String assignToken, String lockToken) {
        if (assignToken != null) {
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                    .withRequestBody(containing("internal%3Ainvitation-assign"))
                    .willReturn(okJson("""
                            {
                              "access_token": "%s",
                              "token_type": "Bearer",
                              "expires_in": 3600,
                              "scope": "internal:invitation-assign"
                            }
                            """.formatted(assignToken))));
        }
        if (lockToken != null) {
            wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                    .withRequestBody(containing("internal%3Ainvitation-lock"))
                    .willReturn(okJson("""
                            {
                              "access_token": "%s",
                              "token_type": "Bearer",
                              "expires_in": 3600,
                              "scope": "internal:invitation-lock"
                            }
                            """.formatted(lockToken))));
        }
    }

    @Test
    void endToEndCreateIdempotentReplayAndScopedReadsWithDownstreamJwtAndCorrelationPropagation() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String fmJwt = jwtHelper.sign("fm-sub-it", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        String carerJwt = jwtHelper.sign("carer-sub-it", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);
        String lockToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK);

        stubOAuth2Tokens(null, lockToken);
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlPathMatching("/api/invitation-locks/.*"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "latitude": 51.5074,
                          "longitude": -0.1278,
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null,
                          "termsVersion": 2
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "grade": "RN",
                          "qualifications": ["BLS", "ACLS"],
                          "location": "Reading",
                          "latitude": 51.4543,
                          "longitude": -0.9781,
                          "visaStatus": "CITIZEN",
                          "maxTravelDistance": 15,
                          "status": "ACTIVE"
                        }
                        """.formatted(carerId, ORG_A))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId + "/availability/blocks"))
                .willReturn(okJson("[]")));

        String createBody = """
                {
                  "bookingId": "%s",
                  "carerId": "%s",
                  "message": "Preferred nurse for ICU"
                }
                """.formatted(bookingId, carerId);

        MvcResult first = mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-create-key-1")
                        .header(CorrelationIds.HEADER_NAME, "corr-it-inv-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andExpect(header().string(CorrelationIds.HEADER_NAME, "corr-it-inv-1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.softExclusionReasons[0]").value("EXCEEDS_CARER_TRAVEL_RADIUS"))
                .andExpect(jsonPath("$.expiresAt").value("2027-05-02T08:00:00Z"))
                .andReturn();

        String createdId = objectMapper.readTree(first.getResponse().getContentAsString()).get("id").asString();

        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/bookings/" + bookingId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + fmJwt))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-it-inv-1")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/carers/" + carerId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + fmJwt))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-it-inv-1")));
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/invitation-locks/" + createdId))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + fmJwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + lockToken))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-it-inv-1"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.carerId", equalTo(carerId.toString())))
                .withRequestBody(matchingJsonPath("$.termsVersion", equalTo("2")))
                .withRequestBody(matchingJsonPath("$.declineWaiting", equalTo("false"))));
        assertTrue(invitationRepository.findById(UUID.fromString(createdId)).orElseThrow().isLockSynced());

        // Idempotent replay with same key returns same invitation ID without duplicate DB row or Kafka event
        MvcResult replay = mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-create-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn();
        assertEquals(createdId, objectMapper.readTree(replay.getResponse().getContentAsString()).get("id").asString());
        assertEquals(1, invitationRepository.count());
        verify(kafkaTemplate, times(1)).send(eq("invitation-events"), eq(createdId), any());

        // Second invite with fresh key for same (bookingId, carerId) fails with DUPLICATE_PENDING_INVITATION
        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-create-key-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.DUPLICATE_PENDING_INVITATION));

        // Carer views own inbox -> sees invitation with invitedBy hidden
        mockMvc.perform(get("/api/invitations/carer/{carerId}", carerId)
                        .param("status", "PENDING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(createdId))
                .andExpect(jsonPath("$.content[0].invitedBy").isEmpty());

        // Facility manager lists shift invitations -> sees invitation with invitedBy populated
        mockMvc.perform(get("/api/invitations/shift/{bookingId}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(createdId))
                .andExpect(jsonPath("$.content[0].invitedBy").value("fm-sub-it"));
    }

    @Test
    void endToEndAcceptDelegatesDualJwtSupersedesCompetingAndSupportsDeclineWithdrawExpiryAndKafkaEvents() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carer1Id = UUID.randomUUID();
        UUID carer2Id = UUID.randomUUID();
        String fmJwt = jwtHelper.sign("fm-sub-it", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        String carer1Jwt = jwtHelper.sign("carer-1-sub", ORG_A, List.of(), carer1Id, SanitasJwtClaims.ROLE_CARER);
        String m2mToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN);
        String lockToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK);

        stubOAuth2Tokens(m2mToken, lockToken);
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathMatching("/api/invitation-locks/.*/release"))
                .willReturn(noContent()));

        Invitation inv1 = new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carer1Id,
                new BigDecimal("40.00"), "Msg", List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW);
        inv1.recordShiftSnapshot(Instant.parse("2027-05-03T08:00:00Z"), Instant.parse("2027-05-03T16:00:00Z"), "London");
        inv1 = invitationRepository.saveAndFlush(inv1);
        Invitation inv2 = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carer2Id,
                new BigDecimal("40.00"), "Msg", List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .willReturn(okJson("""
                        {
                          "success": true,
                          "bookingId": "%s",
                          "carerId": "%s"
                        }
                        """.formatted(bookingId, carer1Id))));

        // Carer 1 accepts with Idempotency-Key -> acquires M2M token, sends Dual-JWT, supersedes inv2
        mockMvc.perform(post("/api/invitations/{id}/respond", inv1.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .header("Idempotency-Key", "it-accept-1")
                        .header(CorrelationIds.HEADER_NAME, "corr-it-accept-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.invitedBy").isEmpty());

        String expectedOrchKey = InvitationService.deriveOrchestratorAcceptKey(inv1.getId(), "it-accept-1");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/oauth2/token"))
                .withRequestBody(containing("internal%3Ainvitation-assign")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + carer1Jwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + m2mToken))
                .withHeader("Idempotency-Key", equalTo(expectedOrchKey))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-it-accept-1"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.carerId", equalTo(carer1Id.toString()))));

        // Lock release on ACCEPT runs inline only for the accepted invitation (at most 1 call);
        // superseded competitors keep lockReleasePending=true for the background maintenance job (Finding 1).
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/invitation-locks/" + inv1.getId() + "/release"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + lockToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/invitation-locks/" + inv2.getId() + "/release")));
        assertFalse(invitationRepository.findById(inv1.getId()).orElseThrow().isLockReleasePending());
        assertFalse(invitationRepository.findById(inv1.getId()).orElseThrow().isLockSynced());
        assertTrue(invitationRepository.findById(inv2.getId()).orElseThrow().isLockReleasePending());

        assertEquals(InvitationStatus.SUPERSEDED, invitationRepository.findById(inv2.getId()).orElseThrow().getStatus());
        verify(kafkaTemplate).send(eq("invitation-events"), eq(inv1.getId().toString()), any(InvitationAccepted.class));
        verify(kafkaTemplate).send(eq("invitation-events"), eq(inv2.getId().toString()), any(InvitationSuperseded.class));

        // Replaying same accept key does not re-call orchestration
        mockMvc.perform(post("/api/invitations/{id}/respond", inv1.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .header("Idempotency-Key", "it-accept-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer")));

        // Orchestration 409 conflict & 500 outcome=UNKNOWN keep invitation PENDING
        UUID conflictBookingId = UUID.randomUUID();
        Invitation invConflict = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, conflictBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + conflictBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(conflictBookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .willReturn(aResponse().withStatus(409)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Overlap\",\"reasonCode\":\"CARER_UNAVAILABLE_OVERLAP\"}")));

        mockMvc.perform(post("/api/invitations/{id}/respond", invConflict.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP));
        assertEquals(InvitationStatus.PENDING, invitationRepository.findById(invConflict.getId()).orElseThrow().getStatus());

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .willReturn(aResponse().withStatus(500)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":500,\"detail\":\"Rollback failed\",\"outcome\":\"UNKNOWN\"}")));

        mockMvc.perform(post("/api/invitations/{id}/respond", invConflict.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));
        assertEquals(InvitationStatus.PENDING, invitationRepository.findById(invConflict.getId()).orElseThrow().getStatus());

        // Carer declines & facility withdraws another invitation
        mockMvc.perform(post("/api/invitations/{id}/respond", invConflict.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .header("Idempotency-Key", "it-decline-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"DECLINE\",\"reason\":\"Unavailable\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.responseReason").value("Unavailable"));
        verify(kafkaTemplate).send(eq("invitation-events"), eq(invConflict.getId().toString()), any(InvitationDeclined.class));

        Invitation invToWithdraw = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, UUID.randomUUID(), carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        mockMvc.perform(post("/api/invitations/{id}/withdraw", invToWithdraw.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-withdraw-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"No longer needed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
        verify(kafkaTemplate).send(eq("invitation-events"), eq(invToWithdraw.getId().toString()), any(InvitationWithdrawn.class));

        // Overdue PENDING invitation expires via respond (persisted EXPIRED in DB + 409 INVITATION_EXPIRED)
        Invitation invOverdueRespond = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, UUID.randomUUID(), carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.minusSeconds(30), "fm-sub-it", FIXED_NOW.minusSeconds(3600)));
        mockMvc.perform(post("/api/invitations/{id}/respond", invOverdueRespond.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.INVITATION_EXPIRED));
        assertEquals(InvitationStatus.EXPIRED, invitationRepository.findById(invOverdueRespond.getId()).orElseThrow().getStatus());

        // Scheduled expiry batch transitions remaining overdue PENDING rows in DB
        Invitation invOverdueBatch = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, UUID.randomUUID(), carer2Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.minusSeconds(1), "fm-sub-it", FIXED_NOW.minusSeconds(3600)));
        assertEquals(1, invitationService.expireOverdueInvitationsBatch());
        assertEquals(InvitationStatus.EXPIRED, invitationRepository.findById(invOverdueBatch.getId()).orElseThrow().getStatus());
        verify(kafkaTemplate, atLeastOnce()).send(eq("invitation-events"), eq(invOverdueBatch.getId().toString()), any(InvitationExpired.class));

        // Kafka BookingEventConsumer handles BookingBooked, BookingCancelled, and BookingModified against real H2
        UUID kafkaBooking1 = UUID.randomUUID();
        Invitation kafkaBookedOther = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, kafkaBooking1, carer2Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        BookingBooked bookedEvent = new BookingBooked(kafkaBooking1, carer1Id, 1L, "admin-sub");
        bookedEvent.setOccurredAt(FIXED_NOW.plusSeconds(10));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 0L, kafkaBooking1.toString(), bookedEvent));
        assertEquals(InvitationStatus.SUPERSEDED, invitationRepository.findById(kafkaBookedOther.getId()).orElseThrow().getStatus());

        UUID kafkaBooking2 = UUID.randomUUID();
        Invitation kafkaCancelInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, kafkaBooking2, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        BookingCancelled cancelledEvent = new BookingCancelled(kafkaBooking2, "Closed", null, 1L, "fm-sub");
        cancelledEvent.setOccurredAt(FIXED_NOW.plusSeconds(10));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 1L, kafkaBooking2.toString(), cancelledEvent));
        assertEquals(InvitationStatus.WITHDRAWN, invitationRepository.findById(kafkaCancelInv.getId()).orElseThrow().getStatus());
        assertEquals(InvitationService.REASON_BOOKING_CANCELLED,
                invitationRepository.findById(kafkaCancelInv.getId()).orElseThrow().getResponseReason());

        UUID kafkaBooking3 = UUID.randomUUID();
        Invitation kafkaModInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, kafkaBooking3, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        BookingChanges higherRate = new BookingChanges();
        higherRate.setHourlyRate(new BigDecimal("45.00"));
        BookingModified higherRateEvent = new BookingModified(kafkaBooking3, higherRate, "Bonus", 1L, "fm-sub");
        higherRateEvent.setOccurredAt(FIXED_NOW.plusSeconds(10));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 2L, kafkaBooking3.toString(), higherRateEvent));
        assertEquals(InvitationStatus.PENDING, invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getStatus());

        BookingChanges lowerRate = new BookingChanges();
        lowerRate.setHourlyRate(new BigDecimal("35.00"));
        BookingModified lowerRateEvent = new BookingModified(kafkaBooking3, lowerRate, "Rate cut", 2L, "fm-sub");
        lowerRateEvent.setOccurredAt(FIXED_NOW.plusSeconds(20));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 3L, kafkaBooking3.toString(), lowerRateEvent));
        assertEquals(InvitationStatus.WITHDRAWN, invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getStatus());
        assertEquals(InvitationService.REASON_SHIFT_TERMS_MODIFIED,
                invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getResponseReason());
    }

    @Test
    void realDatabaseCoversConcurrentCompetitorSupersedingTermsDriftStaleReplayConcurrentWithdrawAndDirectBooking() throws Exception {
        UUID carer1Id = UUID.randomUUID();
        UUID carer2Id = UUID.randomUUID();
        UUID carer3Id = UUID.randomUUID();
        String carer1Jwt = jwtHelper.sign("carer-1-sub", ORG_A, List.of(), carer1Id, SanitasJwtClaims.ROLE_CARER);
        String fmJwt = jwtHelper.sign("fm-sub-it", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        String m2mToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN);
        String lockToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK);

        stubOAuth2Tokens(m2mToken, lockToken);
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathMatching("/api/invitation-locks/.*/release"))
                .willReturn(noContent()));

        // Finding 1 (real H2): BookingEventConsumer supersedes competitors WHILE /assign-carer is in flight;
        // ACCEPT must commit on its own transaction and still return 200 ACCEPTED.
        UUID raceBookingId = UUID.randomUUID();
        Invitation primary = new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, raceBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW);
        primary.recordShiftSnapshot(Instant.parse("2027-05-03T08:00:00Z"), Instant.parse("2027-05-03T16:00:00Z"), "London");
        primary = invitationRepository.saveAndFlush(primary);
        Invitation comp1 = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, raceBookingId, carer2Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        Invitation comp2 = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, raceBookingId, carer3Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + raceBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(raceBookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .willReturn(okJson("{\"success\":true}")));

        // Simulate BookingBooked arriving at BookingEventConsumer concurrently with /assign-carer
        onAssignCarerRequest = serveEvent -> {
            if (serveEvent.getRequest().getBodyAsString().contains(raceBookingId.toString())) {
                BookingBooked concurrentBooked = new BookingBooked(raceBookingId, carer1Id, 1L, "carer-1-sub");
                concurrentBooked.setOccurredAt(FIXED_NOW.plusSeconds(1));
                bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                        "booking-events", 0, 10L, raceBookingId.toString(), concurrentBooked));
            }
        };

        mockMvc.perform(post("/api/invitations/{id}/respond", primary.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .header("Idempotency-Key", "it-race-comp-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        onAssignCarerRequest = null;
        assertEquals(InvitationStatus.ACCEPTED, invitationRepository.findById(primary.getId()).orElseThrow().getStatus());
        assertEquals(InvitationStatus.SUPERSEDED, invitationRepository.findById(comp1.getId()).orElseThrow().getStatus());
        assertEquals(InvitationStatus.SUPERSEDED, invitationRepository.findById(comp2.getId()).orElseThrow().getStatus());

        // Finding 2 (real H2): Terms worsened without any BookingModified Kafka event -> withdraws & returns 409
        UUID driftBookingId = UUID.randomUUID();
        Invitation drifted = new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, driftBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW);
        drifted.recordShiftSnapshot(Instant.parse("2027-05-03T08:00:00Z"), Instant.parse("2027-05-03T16:00:00Z"), "London");
        drifted = invitationRepository.saveAndFlush(drifted);

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + driftBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 12.00,
                          "location": "Manchester",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(driftBookingId, ORG_A, FAC_1))));

        mockMvc.perform(post("/api/invitations/{id}/respond", drifted.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.INVITATION_NOT_PENDING));
        assertEquals(InvitationStatus.WITHDRAWN, invitationRepository.findById(drifted.getId()).orElseThrow().getStatus());
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .withRequestBody(containing(driftBookingId.toString())));

        // Finding 3 (real H2): Replaying old booking events older than invitation.createdAt keeps it PENDING
        UUID replayBookingId = UUID.randomUUID();
        Invitation newerInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, replayBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        BookingBooked oldBooked = new BookingBooked(replayBookingId, carer2Id, 1L, "admin");
        oldBooked.setOccurredAt(FIXED_NOW.minusSeconds(120));
        BookingCancelled oldCancelled = new BookingCancelled(replayBookingId, "Old", carer2Id, 2L, "admin");
        oldCancelled.setOccurredAt(FIXED_NOW.minusSeconds(60));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 20L, replayBookingId.toString(), oldBooked));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 21L, replayBookingId.toString(), oldCancelled));
        assertEquals(InvitationStatus.PENDING, invitationRepository.findById(newerInv.getId()).orElseThrow().getStatus());

        // Finding 4 (real H2): Manager withdraws while /assign-carer is in flight -> confirmed booking wins as ACCEPTED
        UUID withdrawRaceBookingId = UUID.randomUUID();
        Invitation withdrawRaceInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, withdrawRaceBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + withdrawRaceBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null
                        }
                        """.formatted(withdrawRaceBookingId, ORG_A, FAC_1))));
        UUID withdrawRaceInvId = withdrawRaceInv.getId();
        onAssignCarerRequest = serveEvent -> {
            if (serveEvent.getRequest().getBodyAsString().contains(withdrawRaceBookingId.toString())) {
                try {
                    mockMvc.perform(post("/api/invitations/{id}/withdraw", withdrawRaceInvId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Race withdraw\"}"));
                } catch (Exception ignored) {
                }
            }
        };

        mockMvc.perform(post("/api/invitations/{id}/respond", withdrawRaceInvId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        onAssignCarerRequest = null;
        assertEquals(InvitationStatus.ACCEPTED, invitationRepository.findById(withdrawRaceInvId).orElseThrow().getStatus());

        // Finding 5 + Finding 7 (real H2): Direct booking of invited carer WITH committed availability block
        // reconciles PENDING invitation to ACCEPTED without calling orchestration
        UUID directBookingId = UUID.randomUUID();
        Invitation directInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, directBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + directBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(directBookingId, ORG_A, FAC_1, carer1Id))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carer1Id + "/availability/blocks"))
                .willReturn(okJson("""
                        [
                          {
                            "id": "%s",
                            "carerId": "%s",
                            "bookingId": "%s",
                            "startTime": "2027-05-03T08:00:00Z",
                            "endTime": "2027-05-03T16:00:00Z"
                          }
                        ]
                        """.formatted(UUID.randomUUID(), carer1Id, directBookingId))));

        mockMvc.perform(post("/api/invitations/{id}/respond", directInv.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        assertEquals(InvitationStatus.ACCEPTED, invitationRepository.findById(directInv.getId()).orElseThrow().getStatus());
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .withRequestBody(containing(directBookingId.toString())));

        // Finding 7 (real H2): BOOKED for this carer WITHOUT availability block still routes through orchestration
        UUID missingBlockBookingId = UUID.randomUUID();
        Invitation missingBlockInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, missingBlockBookingId, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + missingBlockBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-04T08:00:00Z",
                          "endTime": "2027-05-04T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "requiredQualifications": ["BLS"],
                          "status": "BOOKED",
                          "assignedCarerId": "%s"
                        }
                        """.formatted(missingBlockBookingId, ORG_A, FAC_1, carer1Id))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carer1Id + "/availability/blocks"))
                .willReturn(okJson("[]")));

        mockMvc.perform(post("/api/invitations/{id}/respond", missingBlockInv.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carer1Jwt)
                        .header("Idempotency-Key", "it-missing-block-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .withRequestBody(containing(missingBlockBookingId.toString())));
    }

    @Test
    void realDatabaseCoversHeldShiftLockRefusalResumeAfterUncertainFailureStuckCleanupReleaseRetryAndBackfill() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String fmJwt = jwtHelper.sign("fm-sub-it", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        String carerJwt = jwtHelper.sign("carer-sub-it", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);
        String lockToken = jwtHelper.signM2m("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK);

        stubOAuth2Tokens(null, lockToken);
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + bookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "latitude": 51.5074,
                          "longitude": -0.1278,
                          "requiredQualifications": ["BLS"],
                          "status": "HELD",
                          "assignedCarerId": null,
                          "termsVersion": 7
                        }
                        """.formatted(bookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "grade": "RN",
                          "qualifications": ["BLS"],
                          "location": "London",
                          "latitude": 51.5150,
                          "longitude": -0.1410,
                          "visaStatus": "CITIZEN",
                          "maxTravelDistance": 25,
                          "status": "ACTIVE"
                        }
                        """.formatted(carerId, ORG_A))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/carers/" + carerId + "/availability/blocks"))
                .willReturn(okJson("[]")));

        // 1. HELD shift with declineWaiting=false -> 409 CARERS_WAITING removes PREPARING row + idempotency key
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlPathMatching("/api/invitation-locks/.*"))
                .willReturn(aResponse().withStatus(409)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":409,\"detail\":\"Carers are waiting\",\"reasonCode\":\"CARERS_WAITING\"}")));

        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-held-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s"
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARERS_WAITING));
        assertEquals(0, invitationRepository.count());
        assertEquals(0, idempotencyRecordRepository.count());

        // 1b. A busy shift (503 TRY_AGAIN_SHORTLY) is passed on as it is, and the key can be used again
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlPathMatching("/api/invitation-locks/.*"))
                .willReturn(aResponse().withStatus(503)
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                        .withBody("{\"status\":503,\"detail\":\"Busy\",\"reasonCode\":\"TRY_AGAIN_SHORTLY\"}")));
        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-held-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"%s\",\"carerId\":\"%s\"}".formatted(bookingId, carerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.TRY_AGAIN_SHORTLY))
                .andExpect(jsonPath("$.outcome").doesNotExist());
        assertEquals(0, invitationRepository.count());
        assertEquals(0, idempotencyRecordRepository.count());

        // 2. Uncertain 500 during lock acquisition leaves PREPARING hidden from reads & lists, then same key resumes to PENDING
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlPathMatching("/api/invitation-locks/.*"))
                .willReturn(aResponse().withStatus(500).withBody("{\"status\":500,\"detail\":\"Boom\"}")));

        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-resume-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "declineWaiting": true
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.outcome").value("UNKNOWN"));

        assertEquals(1, invitationRepository.count());
        Invitation preparing = invitationRepository.findAll().getFirst();
        assertEquals(InvitationStatus.PREPARING, preparing.getStatus());

        // PREPARING is invisible on GET, carer inbox, and shift list, and rejects respond/withdraw with 404
        mockMvc.perform(get("/api/invitations/{id}", preparing.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/invitations/carer/{carerId}", carerId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mockMvc.perform(get("/api/invitations/shift/{bookingId}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mockMvc.perform(post("/api/invitations/{id}/respond", preparing.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + carerJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isNotFound());

        // Same Idempotency-Key resumes at Step 2 with original termsVersion=7 and declineWaiting=true -> 201 PENDING
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/invitation-locks/" + preparing.getId()))
                .willReturn(noContent()));

        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-resume-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s",
                                  "declineWaiting": true
                                }
                                """.formatted(bookingId, carerId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(preparing.getId().toString()))
                .andExpect(jsonPath("$.status").value("PENDING"));

        wireMock.verify(2, putRequestedFor(urlEqualTo("/api/invitation-locks/" + preparing.getId()))
                .withRequestBody(matchingJsonPath("$.termsVersion", equalTo("7")))
                .withRequestBody(matchingJsonPath("$.declineWaiting", equalTo("true"))));
        assertTrue(invitationRepository.findById(preparing.getId()).orElseThrow().isLockSynced());

        // 3. Stuck PREPARING (>60s old): cleanup aborts DB + deletes idempotency record, retries failed release cleanly
        Invitation stuck = invitationRepository.saveAndFlush(Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, UUID.randomUUID(), carerId,
                new BigDecimal("40.00"), 1L, null, List.of(), FIXED_NOW.plusSeconds(7200),
                "fm-sub-it", FIXED_NOW.minusSeconds(120)));
        idempotencyRecordRepository.saveAndFlush(new com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord(
                "it-stuck-key", "CREATE", stuck.getId(), "CREATE:fp", FIXED_NOW.minusSeconds(120)));

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/invitation-locks/" + stuck.getId() + "/release"))
                .willReturn(aResponse().withStatus(503)));
        assertEquals(1, invitationService.cleanupStuckPreparingInvitationsBatch());
        assertEquals(InvitationStatus.ABORTED, invitationRepository.findById(stuck.getId()).orElseThrow().getStatus());
        assertTrue(invitationRepository.findById(stuck.getId()).orElseThrow().isLockReleasePending());
        assertTrue(idempotencyRecordRepository.findById("it-stuck-key").isEmpty());

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/api/invitation-locks/" + stuck.getId() + "/release"))
                .willReturn(noContent()));
        assertEquals(1, invitationService.retryPendingLockReleasesBatch());
        // Finding 2: ABORTED row is deleted once release is confirmed
        assertTrue(invitationRepository.findById(stuck.getId()).isEmpty());
        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/invitation-locks/" + stuck.getId() + "/release"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + lockToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER));

        // 4. Pre-existing PENDING row (lockSynced=false) is backfilled with M2M-only auth, termsVersion=null, declineWaiting=false
        UUID legacyBookingId = UUID.randomUUID();
        Invitation legacyPending = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, legacyBookingId, carerId,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        assertFalse(legacyPending.isLockSynced());

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo("/api/invitation-locks/" + legacyPending.getId()))
                .willReturn(noContent()));

        assertEquals(1, invitationService.backfillMissingInvitationLocksBatch());
        assertTrue(invitationRepository.findById(legacyPending.getId()).orElseThrow().isLockSynced());
        wireMock.verify(1, putRequestedFor(urlEqualTo("/api/invitation-locks/" + legacyPending.getId()))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + lockToken))
                .withoutHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER)
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(legacyBookingId.toString())))
                .withRequestBody(matchingJsonPath("$.carerId", equalTo(carerId.toString())))
                .withRequestBody(matchingJsonPath("$.declineWaiting", equalTo("false")))
                .withRequestBody(matchingJsonPath("$.termsVersion", absent())));

        // 5. Finding 5 (real H2): BookingCancelled arriving between PUT lock and PENDING promotion aborts PREPARING,
        // prevents promotion / InvitationCreated emission, and releases + deletes the aborted row.
        UUID cancelRaceBookingId = UUID.randomUUID();
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlEqualTo("/api/bookings/" + cancelRaceBookingId))
                .willReturn(okJson("""
                        {
                          "id": "%s",
                          "organisationId": "%s",
                          "facilityId": "%s",
                          "shift": "DAY",
                          "startTime": "2027-05-03T08:00:00Z",
                          "endTime": "2027-05-03T16:00:00Z",
                          "grade": "RN",
                          "hourlyRate": 40.00,
                          "location": "London",
                          "latitude": 51.5074,
                          "longitude": -0.1278,
                          "requiredQualifications": ["BLS"],
                          "status": "OPEN",
                          "assignedCarerId": null,
                          "termsVersion": 1
                        }
                        """.formatted(cancelRaceBookingId, ORG_A, FAC_1))));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlPathMatching("/api/invitation-locks/.*"))
                .willReturn(noContent()));
        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathMatching("/api/invitation-locks/.*/release"))
                .willReturn(noContent()));
        reset(kafkaTemplate);

        onAcquireLockRequest = serveEvent -> {
            if (serveEvent.getRequest().getBodyAsString().contains(cancelRaceBookingId.toString())) {
                BookingCancelled cancelled = new BookingCancelled(cancelRaceBookingId, "Cancelled mid-prepare", null, 2L, "fm-sub-it");
                cancelled.setOccurredAt(FIXED_NOW.plusSeconds(1));
                bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                        "booking-events", 0, 99L, cancelRaceBookingId.toString(), cancelled));
            }
        };

        mockMvc.perform(post("/api/invitations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + fmJwt)
                        .header("Idempotency-Key", "it-cancel-race-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "carerId": "%s"
                                }
                                """.formatted(cancelRaceBookingId, carerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.INVITATION_NOT_PENDING));
        onAcquireLockRequest = null;

        // No InvitationCreated emitted, no surviving PENDING/ABORTED row for the cancelled shift
        verify(kafkaTemplate, times(0)).send(any(), any(), any());
        assertTrue(invitationRepository.findByBookingIdAndStatusIn(cancelRaceBookingId, InvitationStatus.ACTIVE_STATUSES).isEmpty());
        assertTrue(idempotencyRecordRepository.findById("it-cancel-race-key").isEmpty());
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        Clock fixedTestClock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        TestJwtHelper testJwtHelper() {
            return new TestJwtHelper();
        }

        @Bean
        @Primary
        JwtDecoder testJwtDecoder(TestJwtHelper helper) {
            return NimbusJwtDecoder.withPublicKey(helper.publicKey).build();
        }
    }

    static final class TestJwtHelper {
        private final RSAPublicKey publicKey;
        private final JwtEncoder encoder;

        TestJwtHelper() {
            try {
                KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
                gen.initialize(2048);
                KeyPair kp = gen.generateKeyPair();
                this.publicKey = (RSAPublicKey) kp.getPublic();
                RSAKey rsaKey = new RSAKey.Builder(this.publicKey)
                        .privateKey((RSAPrivateKey) kp.getPrivate())
                        .keyID("inv-it-key")
                        .build();
                JWKSource<SecurityContext> jwks = new ImmutableJWKSet<>(new JWKSet(rsaKey));
                this.encoder = new NimbusJwtEncoder(jwks);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        String sign(String subject, UUID orgId, List<UUID> facilityIds, UUID carerId, String... roles) {
            JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("inv-it-key").build();
            JwtClaimsSet.Builder builder = JwtClaimsSet.builder()
                    .issuer("http://127.0.0.1:8009")
                    .subject(subject)
                    .issuedAt(Instant.now().minusSeconds(60))
                    .expiresAt(Instant.now().plusSeconds(3600))
                    .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(roles))
                    .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString());
            if (facilityIds != null && !facilityIds.isEmpty()) {
                builder.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, facilityIds.stream().map(UUID::toString).toList());
            }
            if (carerId != null) {
                builder.claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString());
            }
            return encoder.encode(JwtEncoderParameters.from(header, builder.build())).getTokenValue();
        }

        String signM2m(String clientId, String scope) {
            JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("inv-it-key").build();
            JwtClaimsSet claims = JwtClaimsSet.builder()
                    .issuer("http://127.0.0.1:8009")
                    .subject(clientId)
                    .issuedAt(Instant.now().minusSeconds(60))
                    .expiresAt(Instant.now().plusSeconds(3600))
                    .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, clientId)
                    .claim(SanitasJwtClaims.CLAIM_SCOPE, scope)
                    .build();
            return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        }
    }
}
