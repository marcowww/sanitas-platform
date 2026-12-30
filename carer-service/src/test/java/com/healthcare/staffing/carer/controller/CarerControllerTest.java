package com.healthcare.staffing.carer.controller;

import com.healthcare.staffing.carer.config.CarerSecurityConfig;
import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.domain.CarerAvailabilityBlock;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.service.CarerService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CarerController.class)
@Import(CarerSecurityConfig.class)
class CarerControllerTest {

    private static final String VALID_M2M_TOKEN = "valid-m2m";
    private static final String VALID_M2M_HEADER = SanitasJwtClaims.BEARER_PREFIX + VALID_M2M_TOKEN;
    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID CARER_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CarerService carerService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUpM2mDecoder() {
        Jwt m2mJwt = Jwt.withTokenValue(VALID_M2M_TOKEN)
                .header("alg", "RS256")
                .subject("booking-orchestration-service")
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE)
                .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "booking-orchestration-service")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        lenient().when(jwtDecoder.decode(VALID_M2M_TOKEN)).thenReturn(m2mJwt);
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtWithRole(String role) {
        return jwt()
                .jwt(j -> {
                    j.subject("user-" + role.toLowerCase())
                            .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                            .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString());
                    if (SanitasJwtClaims.ROLE_FACILITY_MANAGER.equals(role)) {
                        j.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(FAC_ID.toString()));
                    }
                    if (SanitasJwtClaims.ROLE_CARER.equals(role)) {
                        j.claim(SanitasJwtClaims.CLAIM_CARER_ID, CARER_ID.toString());
                    }
                })
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtWithAuthority(String authority) {
        return jwt()
                .jwt(j -> j.subject("booking-orchestration-reconciler")
                        .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "booking-orchestration-reconciler")
                        .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE))
                .authorities(new SimpleGrantedAuthority(authority));
    }

    @Test
    void createCarerValidatesEmailRequiredFieldsAndStrictDistance() throws Exception {
        mockMvc.perform(post("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "firstName": "",
                                  "lastName": "Nurse",
                                  "email": "not-an-email",
                                  "phone": "+440000000001",
                                  "location": "London",
                                  "grade": "RN",
                                  "visaStatus": "CITIZEN",
                                  "maxTravelDistance": -5
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].message", hasItem("firstName is required")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("email must be a valid email address")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("maxTravelDistance must be non-negative")));

        mockMvc.perform(post("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "firstName": "Synthetic",
                                  "lastName": "Nurse",
                                  "email": "nurse@example.test",
                                  "phone": "+440000000001",
                                  "location": "London",
                                  "grade": "RN",
                                  "visaStatus": "CITIZEN",
                                  "maxTravelDistance": 30.5
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("maxTravelDistance must be a JSON integer"));

        verifyNoInteractions(carerService);
    }

    @Test
    void updateCarerRejectsInvalidTypesAndUnknownFields() throws Exception {
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"maxTravelDistance\":\"40\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("maxTravelDistance must be a JSON integer"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"unknownField\":\"bad\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown update field: unknownField"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"email\":\"bad-email\",\"location\":\"\\u2003\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("email must be a valid email address")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("location must not be blank")));

        verifyNoInteractions(carerService);
    }

    @Test
    void getAllCarersReturnsPaginatedResponseAndValidatesBounds() throws Exception {
        Carer carer = new Carer(
                "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        when(carerService.getCarers(any(SanitasPrincipal.class), eq(0), eq(10))).thenReturn(new PageResponse<>(
                List.of(CarerResponse.from(carer)), 0, 10, 1L, 1, true, true));

        mockMvc.perform(get("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(carer.getId().toString()))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10));

        when(carerService.getCarers(any(SanitasPrincipal.class), eq(-1), eq(20)))
                .thenThrow(new DomainValidationException("page must be greater than or equal to 0"));
        mockMvc.perform(get("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .param("page", "-1")
                        .param("size", "20"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("page must be greater than or equal to 0"));
    }

    @Test
    void blockAvailabilityRejectsInvalidTimeRangeAndReturnsBlockResponses() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T16:00:00Z",
                                  "endTime": "2027-04-01T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("endTime must be after startTime")));

        CarerAvailabilityBlock block = new CarerAvailabilityBlock(
                carerId, bookingId,
                Instant.parse("2027-04-01T08:00:00Z"), Instant.parse("2027-04-01T16:00:00Z"),
                "admin");
        when(carerService.getCarerAvailabilityBlocks(any(SanitasPrincipal.class), eq(carerId))).thenReturn(List.of(block));

        mockMvc.perform(get("/api/carers/{id}/availability/blocks", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$[0].blockedBy").value("admin"));
    }

    @Test
    void missingCarerReturnsProblemDetailNotFound() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.getCarer(any(SanitasPrincipal.class), eq(carerId)))
                .thenThrow(new ResourceNotFoundException("Carer not found: " + carerId));

        mockMvc.perform(get("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header("X-Correlation-Id", "corr-carer-404"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Correlation-Id", "corr-carer-404"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_NOT_FOUND))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Carer not found: " + carerId))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-404"));
    }

    @Test
    void overlappingAvailabilityReturnsProblemDetailConflict() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        doThrow(new DomainConflictException("Carer has overlapping availability blocks during this time"))
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00Z",
                                  "endTime": "2027-04-01T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Carer has overlapping availability blocks during this time"))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-409"));
    }

    @Test
    void duplicateEmailDataIntegrityViolationDoesNotExposeEmailOrSqlConstraint() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.updateCarer(any(SanitasPrincipal.class), any(), any(CarerUpdates.class), any()))
                .thenThrow(new DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"carers_email_key\" Detail: Key (email)=(private.nurse@example.test)"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"email\":\"private.nurse@example.test\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Request conflicts with existing data constraints"))
                .andExpect(jsonPath("$.detail", not(containsString("carers_email_key"))))
                .andExpect(jsonPath("$.detail", not(containsString("private.nurse@example.test"))));
    }

    @Test
    void unexpectedExceptionReturnsGenericProblemDetail() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.getCarer(any(SanitasPrincipal.class), eq(carerId)))
                .thenThrow(new RuntimeException("Sensitive DB failure for +447700900999"));

        mockMvc.perform(get("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.detail", not(containsString("447700900999"))));
    }

    @Test
    void updateCarerStatusValidatesInputAndReturnsUpdatedStatus() throws Exception {
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"missing status\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].message", hasItem("status is required")));

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"INVALID_STATUS\",\"reason\":\"bad enum\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        Carer suspended = new Carer(
                "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        suspended.setId(carerId);
        suspended.setStatus(Carer.CarerStatus.SUSPENDED);
        when(carerService.updateCarerStatus(any(SanitasPrincipal.class), eq(carerId), eq(Carer.CarerStatus.SUSPENDED), eq("Compliance check")))
                .thenReturn(suspended);

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\",\"reason\":\"Compliance check\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(carerId.toString()))
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
    }

    @Test
    void optimisticLockingFailureReturnsProblemDetailConflict() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.updateCarer(any(SanitasPrincipal.class), any(), any(CarerUpdates.class), any()))
                .thenThrow(new ObjectOptimisticLockingFailureException(Carer.class, carerId));

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header("X-Correlation-Id", "corr-carer-optlock-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"location\":\"Manchester\"},\"updateReason\":\"Relocated\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Carer was modified concurrently; please retry with the latest state"))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-optlock-409"));
    }

    @Test
    void availabilityExclusionConstraintViolationReturnsProblemDetailConflict() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        doThrow(new DataIntegrityViolationException(
                "ERROR: conflicting key value violates exclusion constraint \"excl_carer_availability_blocks_no_overlap\""))
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-excl-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00Z",
                                  "endTime": "2027-04-01T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Request conflicts with existing data constraints"))
                .andExpect(jsonPath("$.detail", not(containsString("excl_carer_availability_blocks_no_overlap"))))
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-excl-409"));
    }

    @Test
    void pessimisticLockAndTimeoutFailuresReturnProblemDetailConflict() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        doThrow(new org.springframework.dao.PessimisticLockingFailureException("ERROR: canceling statement due to lock timeout"))
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-pesslock-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00Z",
                                  "endTime": "2027-04-01T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Carer is locked by a concurrent operation; please retry"))
                .andExpect(jsonPath("$.detail", not(containsString("canceling statement"))))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-pesslock-409"));

        doThrow(new jakarta.persistence.LockTimeoutException("lock timeout on carers"))
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00Z",
                                  "endTime": "2027-04-01T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void blockAndUnblockForwardIdempotencyKeyHeader() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-04-02T08:00:00Z");
        Instant end= Instant.parse("2027-04-02T16:00:00Z");

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "idem-block-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-02T08:00:00Z",
                                  "endTime": "2027-04-02T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).blockAvailability(any(SanitasPrincipal.class), eq(carerId), eq(start), eq(end), eq(bookingId), eq("idem-block-key-1"), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "idem-unblock-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "unblockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).unblockAvailability(any(SanitasPrincipal.class), eq(carerId), eq(bookingId), eq("idem-unblock-key-1"), isNull());
    }

    @Test
    void blockAndUnblockForwardTheBlockTokenAndRejectAnInvalidOne() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String blockBody = """
                { "bookingId": "%s", "startTime": "2027-04-02T08:00:00Z", "endTime": "2027-04-02T16:00:00Z" }
                """.formatted(bookingId);
        String unblockBody = """
                { "bookingId": "%s" }
                """.formatted(bookingId);

        for (String[] call : new String[][] {{"block", blockBody}, {"unblock", unblockBody}}) {
            mockMvc.perform(put("/api/carers/{id}/availability/" + call[0], carerId)
                            .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                            .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                            .header(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, "not a token")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(call[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
        verifyNoInteractions(carerService);

        for (String[] call : new String[][] {{"block", blockBody}, {"unblock", unblockBody}}) {
            mockMvc.perform(put("/api/carers/{id}/availability/" + call[0], carerId)
                            .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                            .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                            .header(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, "request-1:1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(call[1]))
                    .andExpect(status().isNoContent());
        }
        verify(carerService).blockAvailability(any(SanitasPrincipal.class), eq(carerId),
                eq(Instant.parse("2027-04-02T08:00:00Z")), eq(Instant.parse("2027-04-02T16:00:00Z")),
                eq(bookingId), isNull(), eq("request-1:1"));
        verify(carerService).unblockAvailability(
                any(SanitasPrincipal.class), eq(carerId), eq(bookingId), isNull(), eq("request-1:1"));
    }

    @Test
    void invalidIdempotencyKeyReturnsBadRequestProblemDetail() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "bad key with spaces!")
                        .header("X-Correlation-Id", "corr-carer-idem-400")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-02T08:00:00Z",
                                  "endTime": "2027-04-02T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Correlation-Id", "corr-carer-idem-400"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Idempotency-Key must be 1-128 characters of [A-Za-z0-9._:-]"))
                .andExpect(jsonPath("$.correlationId").value("corr-carer-idem-400"));

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "unblockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Idempotency-Key must be 1-128 characters of [A-Za-z0-9._:-]"));

        verifyNoInteractions(carerService);
    }

    @Test
    void unauthenticatedRequestsReturnProblemDetailUnauthorized() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(get("/api/carers"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Authentication is required to access this resource"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/carers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/carers/{id}", carerId))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-02T08:00:00Z",
                                  "endTime": "2027-04-02T16:00:00Z",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401));

        verifyNoInteractions(carerService);
    }

    @Test
    void unauthorizedRolesReturnProblemDetailForbidden() throws Exception {
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "firstName": "Synthetic",
                                  "lastName": "Nurse",
                                  "email": "nurse@example.test",
                                  "phone": "+440000000001",
                                  "location": "London",
                                  "grade": "RN",
                                  "visaStatus": "CITIZEN",
                                  "maxTravelDistance": 30
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.title").value("Forbidden"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Insufficient permissions to access this resource"));

        mockMvc.perform(get("/api/carers")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\",\"reason\":\"Attempt\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(get("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_VERIFIER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        verifyNoInteractions(carerService);
    }

    @Test
    void directServiceBypassOnAvailabilityEndpointsReturnsProblemDetailForbiddenWithoutInvokingService() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String blockBody = """
                {
                  "bookingId": "%s",
                  "startTime": "2027-04-02T08:00:00Z",
                  "endTime": "2027-04-02T16:00:00Z",
                  "blockedBy": "admin"
                }
                """.formatted(bookingId);
        String unblockBody = """
                {
                  "bookingId": "%s",
                  "unblockedBy": "admin"
                }
                """.formatted(bookingId);

        // Missing X-Service-Authorization on /availability/block
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        // Missing X-Service-Authorization on /availability/unblock
        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unblockBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        // Invalid/expired service token
        when(jwtDecoder.decode("invalid-m2m")).thenThrow(new JwtException("Token expired"));
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + "invalid-m2m")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Invalid or expired service authorization token"));

        // Service token with wrong scope
        Jwt wrongScopeJwt = Jwt.withTokenValue("wrong-scope-m2m")
                .header("alg", "RS256")
                .subject("other-service")
                .claim(SanitasJwtClaims.CLAIM_SCOPE, "internal:read")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        when(jwtDecoder.decode("wrong-scope-m2m")).thenReturn(wrongScopeJwt);
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + "wrong-scope-m2m")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Service token lacks required orchestration scope"));

        // User token presented as service token
        Jwt userAsServiceJwt = Jwt.withTokenValue("user-as-service")
                .header("alg", "RS256")
                .subject("user-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        when(jwtDecoder.decode("user-as-service")).thenReturn(userAsServiceJwt);
        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, SanitasJwtClaims.BEARER_PREFIX + "user-as-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unblockBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Invalid service authorization token"));

        verifyNoInteractions(carerService);
    }

    @Test
    void validDualJwtAndSystemReconcilerSucceedOnAvailabilityEndpoints() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID dualBookingId = UUID.randomUUID();
        UUID reconcileBookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-04-03T08:00:00Z");
        Instant end= Instant.parse("2027-04-03T16:00:00Z");

        // blockedBy/unblockedBy omitted; actor is derived from JWT sub / reconciler client_id
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-03T08:00:00Z",
                                  "endTime": "2027-04-03T16:00:00Z"
                                }
                                """.formatted(dualBookingId)))
                .andExpect(status().isNoContent());

        ArgumentCaptor<SanitasPrincipal> fmPrincipal = ArgumentCaptor.forClass(SanitasPrincipal.class);
        verify(carerService).blockAvailability(fmPrincipal.capture(), eq(carerId), eq(start), eq(end), eq(dualBookingId), isNull(), isNull());
        assertEquals("user-facility_manager", fmPrincipal.getValue().auditActor());

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s"
                                }
                                """.formatted(dualBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).unblockAvailability(any(SanitasPrincipal.class), eq(carerId), eq(dualBookingId), isNull(), isNull());

        // Background system reconciler carries SCOPE_internal:reconcile directly without X-Service-Authorization
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-03T08:00:00Z",
                                  "endTime": "2027-04-03T16:00:00Z",
                                  "blockedBy": "spoofed-actor"
                                }
                                """.formatted(reconcileBookingId)))
                .andExpect(status().isNoContent());

        ArgumentCaptor<SanitasPrincipal> recPrincipal = ArgumentCaptor.forClass(SanitasPrincipal.class);
        verify(carerService).blockAvailability(recPrincipal.capture(), eq(carerId), eq(start), eq(end), eq(reconcileBookingId), isNull(), isNull());
        assertEquals("SYSTEM:booking-orchestration-reconciler", recPrincipal.getValue().auditActor());

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s"
                                }
                                """.formatted(reconcileBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).unblockAvailability(any(SanitasPrincipal.class), eq(carerId), eq(reconcileBookingId), isNull(), isNull());
    }

    @Test
    void percentEncodedAvailabilityPathsAndHybridReconcilerTokensAreRejectedWithForbidden() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String blockPayload = """
                {
                  "bookingId": "%s",
                  "startTime": "2027-04-03T08:00:00Z",
                  "endTime": "2027-04-03T16:00:00Z",
                  "blockedBy": "admin"
                }
                """.formatted(bookingId);
        String unblockPayload = """
                {
                  "bookingId": "%s",
                  "unblockedBy": "admin"
                }
                """.formatted(bookingId);

        // Percent-encoded /availability/bl%6Fck and /availability/unbl%6Fck must NOT bypass Dual-JWT filter
        mockMvc.perform(put(java.net.URI.create("/api/carers/" + carerId + "/availability/bl%6Fck"))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        mockMvc.perform(put(java.net.URI.create("/api/carers/" + carerId + "/availability/unbl%6Fck"))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unblockPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        // User JWT carrying both roles and internal:reconcile must NOT bypass Dual-JWT
        Jwt hybridToken = Jwt.withTokenValue("hybrid-reconcile-carer")
                .header("alg", "RS256")
                .subject("misconfigured-user")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .build();
        when(jwtDecoder.decode("hybrid-reconcile-carer")).thenReturn(hybridToken);

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .header("Authorization", "Bearer hybrid-reconcile-carer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Invalid service authorization token"));

        verifyNoInteractions(carerService);

        // Positive control: the exact same percent-encoded paths reach the controller when a valid Dual-JWT is supplied
        mockMvc.perform(put(java.net.URI.create("/api/carers/" + carerId + "/availability/bl%6Fck"))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blockPayload))
                .andExpect(status().isNoContent());

        mockMvc.perform(put(java.net.URI.create("/api/carers/" + carerId + "/availability/unbl%6Fck"))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unblockPayload))
                .andExpect(status().isNoContent());

        verify(carerService).blockAvailability(
                any(SanitasPrincipal.class),
                eq(carerId),
                eq(Instant.parse("2027-04-03T08:00:00Z")),
                eq(Instant.parse("2027-04-03T16:00:00Z")),
                eq(bookingId),
                isNull(),
                isNull());
        verify(carerService).unblockAvailability(any(SanitasPrincipal.class), eq(carerId), eq(bookingId), isNull(), isNull());
    }

    @Test
    void domainForbiddenMapsToProblemDetail403() throws Exception {
        UUID otherCarerId = UUID.randomUUID();
        when(carerService.getCarer(any(SanitasPrincipal.class), eq(otherCarerId)))
                .thenThrow(new DomainForbiddenException("Carer caller can only access their own record"));

        mockMvc.perform(get("/api/carers/{id}", otherCarerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Carer caller can only access their own record"));
    }

    @Test
    void deleteCarerAllowsOrgAdminOnlyAndReturnsNoContent() throws Exception {
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(delete("/api/carers/{id}", carerId))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED));

        mockMvc.perform(delete("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        mockMvc.perform(delete("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));

        verifyNoInteractions(carerService);

        mockMvc.perform(delete("/api/carers/{id}", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN)))
                .andExpect(status().isNoContent());

        verify(carerService).deleteCarer(any(SanitasPrincipal.class), eq(carerId));
    }

    @Test
    void blockAvailabilityEmitsReasonCodesForOverlapInactiveCarerAndExclusionConstraint() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String payload = """
                {
                  "bookingId": "%s",
                  "startTime": "2027-05-01T08:00:00Z",
                  "endTime": "2027-05-01T16:00:00Z"
                }
                """.formatted(bookingId);

        doThrow(DomainConflictException.withReasonCode(
                ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                "Carer has overlapping availability blocks during this time"))
                .when(carerService).blockAvailability(any(), eq(carerId), any(), any(), eq(bookingId), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP));

        doThrow(DomainConflictException.withReasonCode(
                ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                "Carer is not active and cannot be assigned (current status: SUSPENDED)"))
                .when(carerService).blockAvailability(any(), eq(carerId), any(), any(), eq(bookingId), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARER_NOT_ELIGIBLE));

        // PostgreSQL EXCLUDE USING gist (SQLState 23P01 / excl_carer_availability_blocks_no_overlap) maps to CARER_UNAVAILABLE_OVERLAP
        doThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new java.sql.SQLException("conflicting key value violates exclusion constraint \"excl_carer_availability_blocks_no_overlap\"", "23P01")))
                .when(carerService).blockAvailability(any(), eq(carerId), any(), any(), eq(bookingId), isNull(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasonCode").value(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP));
    }

    @Test
    void releaseByBookingRequiresTheReconcileScope() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        when(carerService.releaseBookingBlocks(any(SanitasPrincipal.class), eq(bookingId)))
                .thenReturn(List.of(carerId));
        String body = "{\"bookingId\":\"" + bookingId + "\"}";

        mockMvc.perform(put("/api/carers/availability/release")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/carers/availability/release")
                        .with(jwtWithAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.releasedCarerIds[0]").value(carerId.toString()));
    }
}
