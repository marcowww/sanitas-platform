package com.healthcare.staffing.invitation;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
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

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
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
        wireMock.resetAll();
        reset(kafkaTemplate);
        authorizedClientService.removeAuthorizedClient("invitation-assign-m2m", "invitation-service");
        idempotencyRecordRepository.deleteAll();
        invitationRepository.deleteAll();
    }

    @Test
    void endToEndCreateIdempotentReplayAndScopedReadsWithDownstreamJwtAndCorrelationPropagation() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String fmJwt = jwtHelper.sign("fm-sub-it", ORG_A, List.of(FAC_1), null, SanitasJwtClaims.ROLE_FACILITY_MANAGER);
        String carerJwt = jwtHelper.sign("carer-sub-it", ORG_A, List.of(), carerId, SanitasJwtClaims.ROLE_CARER);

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
                          "assignedCarerId": null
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

        Invitation inv1 = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carer1Id,
                new BigDecimal("40.00"), "Msg", List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        Invitation inv2 = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carer2Id,
                new BigDecimal("40.00"), "Msg", List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));

        wireMock.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/oauth2/token"))
                .willReturn(okJson("""
                        {
                          "access_token": "%s",
                          "token_type": "Bearer",
                          "expires_in": 3600,
                          "scope": "internal:invitation-assign"
                        }
                        """.formatted(m2mToken))));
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
        wireMock.verify(1, postRequestedFor(urlEqualTo("/oauth2/token")));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/booking-orchestration/assign-carer"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + carer1Jwt))
                .withHeader(SanitasJwtClaims.SERVICE_AUTH_HEADER, equalTo("Bearer " + m2mToken))
                .withHeader("Idempotency-Key", equalTo(expectedOrchKey))
                .withHeader(CorrelationIds.HEADER_NAME, equalTo("corr-it-accept-1"))
                .withRequestBody(matchingJsonPath("$.bookingId", equalTo(bookingId.toString())))
                .withRequestBody(matchingJsonPath("$.carerId", equalTo(carer1Id.toString()))));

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
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 0L, kafkaBooking1.toString(),
                new BookingBooked(kafkaBooking1, carer1Id, 1L, "admin-sub")));
        assertEquals(InvitationStatus.SUPERSEDED, invitationRepository.findById(kafkaBookedOther.getId()).orElseThrow().getStatus());

        UUID kafkaBooking2 = UUID.randomUUID();
        Invitation kafkaCancelInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, kafkaBooking2, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 1L, kafkaBooking2.toString(),
                new BookingCancelled(kafkaBooking2, "Closed", null, 1L, "fm-sub")));
        assertEquals(InvitationStatus.WITHDRAWN, invitationRepository.findById(kafkaCancelInv.getId()).orElseThrow().getStatus());
        assertEquals(InvitationService.REASON_BOOKING_CANCELLED,
                invitationRepository.findById(kafkaCancelInv.getId()).orElseThrow().getResponseReason());

        UUID kafkaBooking3 = UUID.randomUUID();
        Invitation kafkaModInv = invitationRepository.saveAndFlush(new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, kafkaBooking3, carer1Id,
                new BigDecimal("40.00"), null, List.of(), FIXED_NOW.plusSeconds(7200), "fm-sub-it", FIXED_NOW));
        BookingChanges higherRate = new BookingChanges();
        higherRate.setHourlyRate(new BigDecimal("45.00"));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 2L, kafkaBooking3.toString(),
                new BookingModified(kafkaBooking3, higherRate, "Bonus", 1L, "fm-sub")));
        assertEquals(InvitationStatus.PENDING, invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getStatus());

        BookingChanges lowerRate = new BookingChanges();
        lowerRate.setHourlyRate(new BigDecimal("35.00"));
        bookingEventConsumer.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 3L, kafkaBooking3.toString(),
                new BookingModified(kafkaBooking3, lowerRate, "Rate cut", 2L, "fm-sub")));
        assertEquals(InvitationStatus.WITHDRAWN, invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getStatus());
        assertEquals(InvitationService.REASON_SHIFT_TERMS_MODIFIED,
                invitationRepository.findById(kafkaModInv.getId()).orElseThrow().getResponseReason());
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
