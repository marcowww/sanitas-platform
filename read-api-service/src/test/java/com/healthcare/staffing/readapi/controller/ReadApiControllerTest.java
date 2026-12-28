package com.healthcare.staffing.readapi.controller;

import com.healthcare.staffing.readapi.config.ReadApiSecurityConfig;
import com.healthcare.staffing.readapi.service.ReadProjectionService;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ReadApiController.class)
@Import(ReadApiSecurityConfig.class)
class ReadApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReadProjectionService readProjectionService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID CARER_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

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

    @Test
    void returnsEligibleShiftsAndEligibleCarersOverJackson3() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();

        EligibleShiftDto shift = new EligibleShiftDto(
                bookingId, facilityId, null, "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);
        EligibleCarerDto carer = new EligibleCarerDto(
                carerId, ORG_ID, "Synthetic", "Nurse",
                "London", "RN", List.of("BLS"), 50, 0.0, true);

        when(readProjectionService.getEligibleShiftsForCarer(any(SanitasPrincipal.class), eq(carerId))).thenReturn(List.of(shift));
        when(readProjectionService.getEligibleCarersForShift(any(SanitasPrincipal.class), eq(bookingId))).thenReturn(List.of(carer));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$[0].hourlyRate").value(35.00));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", bookingId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].carerId").value(carerId.toString()))
                .andExpect(jsonPath("$[0].grade").value("RN"))
                .andExpect(jsonPath("$[0].email").doesNotExist())
                .andExpect(jsonPath("$[0].phone").doesNotExist())
                .andExpect(jsonPath("$[0].visaStatus").doesNotExist());
    }

    @Test
    void invalidUuidAndNegativeMaxDistanceReturnProblemDetailBadRequest() throws Exception {
        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", "not-a-uuid")
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .header("X-Correlation-Id", "corr-read-400"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter 'carerId'"))
                .andExpect(jsonPath("$.correlationId").value("corr-read-400"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", UUID.randomUUID())
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER))
                        .param("maxDistance", "-10"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("maxDistance must be a finite non-negative number"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts/location/{location}",
                        UUID.randomUUID(), "L".repeat(256))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("location must be at most 255 characters"));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers/grade/{grade}",
                        UUID.randomUUID(), "G".repeat(65))
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("grade must be at most 64 characters"));
    }

    @Test
    void unexpectedProjectionErrorReturnsGenericInternalServerError() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(readProjectionService.getEligibleShiftsForCarer(any(SanitasPrincipal.class), eq(carerId)))
                .thenThrow(new RuntimeException("Redis password error on internal.host"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_INTERNAL))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.detail", not(containsString("Redis password"))));
    }

    @Test
    void unauthenticatedProjectionRequestsReturnProblemDetailUnauthorized() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID shiftId = UUID.randomUUID();

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Authentication is required to access this resource"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", shiftId))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Authentication is required to access this resource"));

        verifyNoInteractions(readProjectionService);
    }

    @Test
    void unauthorizedRolesReturnProblemDetailForbidden() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID shiftId = UUID.randomUUID();

        // Carers cannot browse other carers for a shift
        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", shiftId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.title").value("Forbidden"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Insufficient permissions to access this resource"));

        // Verifiers cannot access carer eligibility read projections
        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_VERIFIER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.title").value("Forbidden"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Insufficient permissions to access this resource"));

        verifyNoInteractions(readProjectionService);
    }

    @Test
    void authorizedRolesAndPublicHealthEndpointSucceed() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID shiftId = UUID.randomUUID();

        when(readProjectionService.getEligibleShiftsForCarer(any(SanitasPrincipal.class), eq(carerId))).thenReturn(List.of());
        when(readProjectionService.getEligibleCarersForShift(any(SanitasPrincipal.class), eq(shiftId))).thenReturn(List.of());

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", shiftId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_FACILITY_MANAGER)))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));

        mockMvc.perform(get("/api/read/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Read API Service is healthy"));
    }

    @Test
    void domainForbiddenMapsToProblemDetail403() throws Exception {
        UUID otherCarerId = UUID.randomUUID();
        when(readProjectionService.getEligibleShiftsForCarer(any(SanitasPrincipal.class), eq(otherCarerId)))
                .thenThrow(new DomainForbiddenException("Carer can only view their own eligible shift feed"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", otherCarerId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_CARER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Carer can only view their own eligible shift feed"));
    }

    @Test
    void expiredProjectionOwnershipMetadataMapsToProblemDetail503() throws Exception {
        UUID shiftId = UUID.randomUUID();
        when(readProjectionService.getEligibleCarersForShift(any(SanitasPrincipal.class), eq(shiftId)))
                .thenThrow(new DownstreamServiceException("Shift projection ownership metadata is unavailable; retry after rebuild", 503, null));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", shiftId)
                        .with(jwtWithRole(SanitasJwtClaims.ROLE_ORG_ADMIN)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE))
                .andExpect(jsonPath("$.status").value(503));
    }
}
