package com.healthcare.staffing.carer.controller;

import com.healthcare.staffing.carer.config.CarerSecurityConfig;
import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.domain.CarerAvailabilityBlock;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.service.CarerService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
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
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtWithAuthority(String authority) {
        return jwt().authorities(new SimpleGrantedAuthority(authority));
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
        when(carerService.getCarers(0, 10)).thenReturn(new PageResponse<>(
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

        when(carerService.getCarers(-1, 20))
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
                                  "startTime": "2027-04-01T16:00:00",
                                  "endTime": "2027-04-01T16:00:00",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("endTime must be after startTime")));

        CarerAvailabilityBlock block = new CarerAvailabilityBlock(
                carerId, bookingId,
                LocalDateTime.of(2027, 4, 1, 8, 0), LocalDateTime.of(2027, 4, 1, 16, 0),
                "admin");
        when(carerService.getCarerAvailabilityBlocks(carerId)).thenReturn(List.of(block));

        mockMvc.perform(get("/api/carers/{id}/availability/blocks", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$[0].blockedBy").value("admin"));
    }

    @Test
    void missingCarerReturnsProblemDetailNotFound() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.getCarer(carerId))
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
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00",
                                  "endTime": "2027-04-01T16:00:00",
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
        when(carerService.updateCarer(any(), any(CarerUpdates.class), any()))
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
        when(carerService.getCarer(carerId))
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
        when(carerService.updateCarerStatus(carerId, Carer.CarerStatus.SUSPENDED, "Compliance check"))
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
        when(carerService.updateCarer(any(), any(CarerUpdates.class), any()))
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
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-excl-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00",
                                  "endTime": "2027-04-01T16:00:00",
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
                .andExpect(jsonPath("$.correlationId").value("corr-carer-excl-409"));
    }

    @Test
    void pessimisticLockAndTimeoutFailuresReturnProblemDetailConflict() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        doThrow(new org.springframework.dao.PessimisticLockingFailureException("ERROR: canceling statement due to lock timeout"))
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-carer-pesslock-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00",
                                  "endTime": "2027-04-01T16:00:00",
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
                .when(carerService).blockAvailability(any(), any(), any(), any(), any(), isNull());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-01T08:00:00",
                                  "endTime": "2027-04-01T16:00:00",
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
        LocalDateTime start = LocalDateTime.of(2027, 4, 2, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 4, 2, 16, 0);

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "idem-block-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-02T08:00:00",
                                  "endTime": "2027-04-02T16:00:00",
                                  "blockedBy": "admin"
                                }
                                """.formatted(bookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).blockAvailability(carerId, start, end, bookingId, "admin", "idem-block-key-1");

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

        verify(carerService).unblockAvailability(carerId, bookingId, "admin", "idem-unblock-key-1");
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
                                  "startTime": "2027-04-02T08:00:00",
                                  "endTime": "2027-04-02T16:00:00",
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
                                  "startTime": "2027-04-02T08:00:00",
                                  "endTime": "2027-04-02T16:00:00",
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
                  "startTime": "2027-04-02T08:00:00",
                  "endTime": "2027-04-02T16:00:00",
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
        LocalDateTime start = LocalDateTime.of(2027, 4, 3, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 4, 3, 16, 0);

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-03T08:00:00",
                                  "endTime": "2027-04-03T16:00:00",
                                  "blockedBy": "manager-1"
                                }
                                """.formatted(dualBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).blockAvailability(carerId, start, end, dualBookingId, "manager-1", null);

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "unblockedBy": "manager-1"
                                }
                                """.formatted(dualBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).unblockAvailability(carerId, dualBookingId, "manager-1", null);

        // Background system reconciler carries SCOPE_internal:reconcile directly without X-Service-Authorization
        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
                        .with(jwtWithAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "startTime": "2027-04-03T08:00:00",
                                  "endTime": "2027-04-03T16:00:00",
                                  "blockedBy": "reconciler"
                                }
                                """.formatted(reconcileBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).blockAvailability(carerId, start, end, reconcileBookingId, "reconciler", null);

        mockMvc.perform(put("/api/carers/{id}/availability/unblock", carerId)
                        .with(jwtWithAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bookingId": "%s",
                                  "unblockedBy": "reconciler"
                                }
                                """.formatted(reconcileBookingId)))
                .andExpect(status().isNoContent());

        verify(carerService).unblockAvailability(carerId, reconcileBookingId, "reconciler", null);
    }

    @Test
    void percentEncodedAvailabilityPathsAndHybridReconcilerTokensAreRejectedWithForbidden() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String blockPayload = """
                {
                  "bookingId": "%s",
                  "startTime": "2027-04-03T08:00:00",
                  "endTime": "2027-04-03T16:00:00",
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
                carerId,
                LocalDateTime.of(2027, 4, 3, 8, 0),
                LocalDateTime.of(2027, 4, 3, 16, 0),
                bookingId,
                "admin",
                null);
        verify(carerService).unblockAvailability(carerId, bookingId, "admin", null);
    }
}
