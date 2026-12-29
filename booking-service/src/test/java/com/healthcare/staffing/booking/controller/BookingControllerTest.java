package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.config.BookingSecurityConfig;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.InvalidHourlyRateException;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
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

@WebMvcTest(BookingController.class)
@Import({BookingApiExceptionHandler.class, BookingSecurityConfig.class})
class BookingControllerTest {

    private static final String VALID_M2M_TOKEN = "valid-m2m";
    private static final String VALID_M2M_HEADER = SanitasJwtClaims.BEARER_PREFIX + VALID_M2M_TOKEN;
    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID CARER_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BookingService bookingService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        when(jwtDecoder.decode(VALID_M2M_TOKEN))
                .thenReturn(m2mJwt(VALID_M2M_TOKEN, SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE));
    }

    private static RequestPostProcessor orgAdminJwt() {
        return jwt()
                .jwt(j -> j.subject("admin-sub-1")
                        .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                        .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_ORG_ADMIN));
    }

    private static RequestPostProcessor facilityManagerJwt() {
        return jwt()
                .jwt(j -> j.subject("fm-sub-1")
                        .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                        .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString())
                        .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(FAC_ID.toString())))
                .authorities(new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_FACILITY_MANAGER));
    }

    private static RequestPostProcessor carerJwt() {
        return jwt()
                .jwt(j -> j.subject("carer-sub-1")
                        .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                        .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString())
                        .claim(SanitasJwtClaims.CLAIM_CARER_ID, CARER_ID.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_CARER));
    }

    private static RequestPostProcessor verifierJwt() {
        return jwt()
                .jwt(j -> j.subject("verifier-sub-1")
                        .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_VERIFIER)))
                .authorities(new SimpleGrantedAuthority("ROLE_" + SanitasJwtClaims.ROLE_VERIFIER));
    }

    private static RequestPostProcessor reconcilerJwt() {
        return jwt()
                .jwt(j -> j.subject("booking-orchestration-reconciler")
                        .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "booking-orchestration-reconciler")
                        .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE))
                .authorities(new SimpleGrantedAuthority(SanitasJwtClaims.AUTHORITY_SCOPE_RECONCILE));
    }

    private static Jwt m2mJwt(String tokenValue, String scope) {
        return Jwt.withTokenValue(tokenValue)
                .header("alg", "RS256")
                .subject("booking-orchestration-service")
                .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "booking-orchestration-service")
                .claim(SanitasJwtClaims.CLAIM_SCOPE, scope)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
    }

    private static Jwt userJwt(String tokenValue, String role, String scope) {
        Jwt.Builder builder = Jwt.withTokenValue(tokenValue)
                .header("alg", "RS256")
                .subject("user-" + role.toLowerCase())
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(FAC_ID.toString()))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));
        if (scope != null) {
            builder.claim(SanitasJwtClaims.CLAIM_SCOPE, scope);
        }
        return builder.build();
    }

    @Test
    void createBookingValidatesRequiredFieldsTimeRangeAndStrictRate() throws Exception {
        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T16:00:00Z",
                                  "endTime": "2027-05-01T08:00:00Z",
                                  "grade": "RN",
                                  "hourlyRate": 0,
                                  "location": "London"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.errors[*].message", hasItem("endTime must be after startTime")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("hourlyRate must be positive")));

        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T08:00:00Z",
                                  "endTime": "2027-05-01T16:00:00Z",
                                  "grade": "RN",
                                  "hourlyRate": "35.00",
                                  "location": "London"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("hourlyRate must be a JSON number"));

        verifyNoInteractions(bookingService);
    }

    @Test
    void createBookingReturnsBookingResponseDto() throws Exception {
        UUID facilityId = UUID.randomUUID();
        Booking created = new Booking(
                facilityId, "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", "ICU", List.of("BLS"));
        when(bookingService.createBooking(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(created);

        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T08:00:00Z",
                                  "endTime": "2027-05-01T16:00:00Z",
                                  "grade": "RN",
                                  "hourlyRate": 35.00,
                                  "location": "London",
                                  "specialRequirements": "ICU",
                                  "requiredQualifications": ["BLS"]
                                }
                                """.formatted(facilityId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(created.getId().toString()))
                .andExpect(jsonPath("$.hourlyRate").value(35.00))
                .andExpect(jsonPath("$.status").value("OPEN"));
    }

    @Test
    void invalidHourlyRateScaleReturnsProblemDetailBadRequest() throws Exception {
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .header("X-Correlation-Id", "corr-web-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.501},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Correlation-Id", "corr-web-123"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.title").value("Validation Failed"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors[*].message", hasItem("hourlyRate must have at most 2 decimal places")))
                .andExpect(jsonPath("$.instance").value("/api/bookings/" + bookingId))
                .andExpect(jsonPath("$.correlationId").value("corr-web-123"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void updateBookingRejectsNonNumericRateUnknownFieldAndBlankShift() throws Exception {
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":\"27.50\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("hourlyRate must be a JSON number"));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"unknownField\":\"bad\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Unknown update field: unknownField"));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"shift\":\"   \"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(greaterThanOrEqualTo(1))));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"shift\":\"\\u2003\",\"specialRequirements\":\"" + "x".repeat(256) + "\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("shift must not be blank")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("specialRequirements must be at most 255 characters")));

        verifyNoInteractions(bookingService);

        Booking updated = new Booking(
                UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("27.50"), "Ward A\nWing B", null, List.of("BLS"));
        when(bookingService.updateBooking(any(SanitasPrincipal.class), eq(bookingId), any(BookingUpdates.class), any()))
                .thenReturn(updated);

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.500,\"location\":\"Ward A\\nWing B\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hourlyRate").value(27.50));
    }

    @Test
    void updateBookingValidatesTimeRangeAndCompleteEndpointHandlesStateTransitions() throws Exception {
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "updates": {
                                    "startTime": "2027-05-01T16:00:00Z",
                                    "endTime": "2027-05-01T08:00:00Z"
                                  },
                                  "modificationReason": "bad range"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].message", hasItem("endTime must be after startTime")));

        Booking completed = new Booking(
                UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        completed.setId(bookingId);
        completed.setAssignedCarerId(UUID.randomUUID());
        completed.setStatus(Booking.BookingStatus.COMPLETED);
        when(bookingService.completeBooking(any(SanitasPrincipal.class), eq(bookingId), any(), isNull()))
                .thenReturn(completed);

        mockMvc.perform(post("/api/bookings/{id}/complete", bookingId)
                        .with(orgAdminJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        UUID openId = UUID.randomUUID();
        when(bookingService.completeBooking(any(SanitasPrincipal.class), eq(openId), any(), isNull()))
                .thenThrow(new DomainConflictException("Only BOOKED bookings can be marked COMPLETED (current status: OPEN)"));
        mockMvc.perform(post("/api/bookings/{id}/complete", openId)
                        .with(orgAdminJwt()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void getAllBookingsReturnsPaginatedResponseAndValidatesBounds() throws Exception {
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingService.getBookings(any(SanitasPrincipal.class), isNull(), eq(false), isNull(), eq(0), eq(10))).thenReturn(new PageResponse<>(
                List.of(BookingResponse.from(booking)), 0, 10, 1L, 1, true, true));

        mockMvc.perform(get("/api/bookings")
                        .with(orgAdminJwt())
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(booking.getId().toString()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true));

        when(bookingService.getBookings(any(SanitasPrincipal.class), isNull(), eq(false), isNull(), eq(0), eq(101)))
                .thenThrow(new DomainValidationException("size must be between 1 and 100"));
        mockMvc.perform(get("/api/bookings")
                        .with(orgAdminJwt())
                        .param("page", "0")
                        .param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("size must be between 1 and 100"));
    }

    @Test
    void replacesUnsafeOrMissingCorrelationIdHeaderWithGeneratedUuid() throws Exception {
        when(bookingService.updateBooking(any(SanitasPrincipal.class), any(), any(BookingUpdates.class), any()))
                .thenThrow(new InvalidHourlyRateException("invalid rate"));

        mockMvc.perform(put("/api/bookings/{id}", UUID.randomUUID())
                        .with(orgAdminJwt())
                        .header("X-Correlation-Id", "bad value with spaces")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.50},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Correlation-Id",
                        matchesPattern("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")))
                .andExpect(jsonPath("$.correlationId",
                        matchesPattern("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")));
    }

    @Test
    void missingBookingReturnsProblemDetailNotFound() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getBooking(any(SanitasPrincipal.class), eq(bookingId)))
                .thenThrow(new ResourceNotFoundException("Booking not found: " + bookingId));

        mockMvc.perform(get("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt())
                        .header("X-Correlation-Id", "corr-404"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_NOT_FOUND))
                .andExpect(jsonPath("$.title").value("Resource Not Found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Booking not found: " + bookingId))
                .andExpect(jsonPath("$.correlationId").value("corr-404"));
    }

    @Test
    void bookingConflictReturnsProblemDetailConflict() throws Exception {
        UUID bookingId = UUID.randomUUID();
        doThrow(new DomainConflictException("Booking is not available for assignment"))
                .when(bookingService).bookCarer(any(), any(), any(), any());

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + UUID.randomUUID() + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Booking is not available for assignment"))
                .andExpect(jsonPath("$.correlationId").value("corr-409"));
    }

    @Test
    void dataIntegrityViolationReturnsConflictWithoutExposingSqlDetails() throws Exception {
        UUID bookingId = UUID.randomUUID();
        doThrow(new DataIntegrityViolationException(
                "ERROR: violates check constraint \"chk_bookings_hourly_rate_positive\" Detail: Key=(secret@example.test)"))
                .when(bookingService).bookCarer(any(), any(), any(), any());

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + UUID.randomUUID() + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Request conflicts with existing data constraints"))
                .andExpect(jsonPath("$.detail", not(containsString("chk_bookings"))))
                .andExpect(jsonPath("$.detail", not(containsString("secret@example.test"))));
    }

    @Test
    void optimisticLockingFailureReturnsProblemDetailConflictWithoutExposingInternals() throws Exception {
        UUID bookingId = UUID.randomUUID();
        doThrow(new ObjectOptimisticLockingFailureException(
                "Batch update returned unexpected row count for Booking[secret@example.test]", null))
                .when(bookingService).bookCarer(any(), any(), any(), any());

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header("X-Correlation-Id", "corr-opt-409")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + UUID.randomUUID() + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Booking was modified concurrently; please retry with the latest state"))
                .andExpect(jsonPath("$.detail", not(containsString("Batch update"))))
                .andExpect(jsonPath("$.detail", not(containsString("secret@example.test"))))
                .andExpect(jsonPath("$.correlationId").value("corr-opt-409"));

        doThrow(new OptimisticLockException("Row was updated by another transaction (internal_id=42)"))
                .when(bookingService).bookCarer(any(), any(), any(), any());

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + UUID.randomUUID() + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_CONFLICT))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Booking was modified concurrently; please retry with the latest state"))
                .andExpect(jsonPath("$.detail", not(containsString("internal_id"))));
    }

    @Test
    void malformedJsonAndInvalidUuidReturnBadRequestWithoutExposingInternals() throws Exception {
        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-valid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Malformed or unreadable JSON request body"));

        mockMvc.perform(get("/api/bookings/{id}", "secret.email@example.test")
                        .with(orgAdminJwt()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter 'bookingId'"))
                .andExpect(jsonPath("$.detail", not(containsString("secret.email@example.test"))));
    }

    @Test
    void unexpectedExceptionReturnsGenericInternalServerErrorWithoutLeakingDetails() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getBooking(any(SanitasPrincipal.class), eq(bookingId)))
                .thenThrow(new IllegalStateException("JDBC connection failed for secret.user@example.test"));

        mockMvc.perform(get("/api/bookings/{id}", bookingId)
                        .with(orgAdminJwt()))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_INTERNAL))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.detail", not(containsString("JDBC"))))
                .andExpect(jsonPath("$.detail", not(containsString("secret.user@example.test"))));
    }

    @Test
    void bookAndPulloutForwardIdempotencyKeyAndAssignmentTokenHeaders() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "saga-1:book")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"orchestrator\"}"))
                .andExpect(status().isNoContent());

        verify(bookingService).bookCarer(any(SanitasPrincipal.class), eq(bookingId), eq(carerId), eq("saga-1:book"));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "saga-1:pullout")
                        .header(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, "saga-1:book")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Compensation\",\"pulloutBy\":\"orchestrator\"}"))
                .andExpect(status().isNoContent());

        verify(bookingService).pulloutCarer(
                any(SanitasPrincipal.class), eq(bookingId), eq(carerId), eq("Compensation"), eq("saga-1:pullout"), eq("saga-1:book"));
    }

    @Test
    void malformedIdempotencyKeyOrAssignmentTokenReturnsProblemDetailBadRequest() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "bad key with spaces")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "a".repeat(129))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"reason\",\"pulloutBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .header(IdempotencyKeys.HEADER_NAME, "valid-pullout-key")
                        .header(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, "bad token!")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"reason\",\"pulloutBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER)));

        verifyNoInteractions(bookingService);
    }

    @Test
    void unauthenticatedRequestsReturnProblemDetailUnauthorizedWithCorrelationId() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        when(jwtDecoder.decode("invalid-user-jwt"))
                .thenThrow(new BadJwtException("Signature mismatch for secret-key-id"));

        mockMvc.perform(get("/api/bookings"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(get("/api/bookings/{id}", bookingId))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"reason\",\"pulloutBy\":\"admin\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());

        mockMvc.perform(get("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-user-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_UNAUTHORIZED))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail", not(containsString("secret-key-id"))));

        verifyNoInteractions(bookingService);
    }

    @Test
    void unauthorizedRolesReturnProblemDetailForbidden() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/bookings")
                        .with(carerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T08:00:00Z",
                                  "endTime": "2027-05-01T16:00:00Z",
                                  "grade": "RN",
                                  "hourlyRate": 35.00,
                                  "location": "London"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .with(carerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":35.00},\"modificationReason\":\"test\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/bookings/{id}/cancel", bookingId)
                        .with(carerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cancellationReason\":\"Need to cancel\",\"cancelledBy\":\"carer\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/bookings/{id}/complete", bookingId)
                        .with(carerJwt()))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(get("/api/bookings")
                        .with(verifierJwt()))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(get("/api/bookings/{id}", bookingId)
                        .with(verifierJwt()))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(verifierJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"verifier\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        verifyNoInteractions(bookingService);
    }

    @Test
    void directServiceBypassOnBookAndPulloutIsBlockedWithoutValidOrchestratorM2mToken() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String bookPayload = "{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}";
        String pulloutPayload = "{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Sick\",\"pulloutBy\":\"admin\"}";

        when(jwtDecoder.decode("user-token-as-service"))
                .thenReturn(userJwt("user-token-as-service", SanitasJwtClaims.ROLE_ORG_ADMIN,
                        SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE));
        when(jwtDecoder.decode("wrong-scope-m2m"))
                .thenReturn(m2mJwt("wrong-scope-m2m", SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE));
        when(jwtDecoder.decode("invalid-m2m"))
                .thenThrow(new BadJwtException("Invalid service token signature"));

        // Missing X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pulloutPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        // Blank Bearer token in X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        // User JWT (contains roles) presented as X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer user-token-as-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer user-token-as-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pulloutPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        // Wrong-scope M2M JWT presented as X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer wrong-scope-m2m")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        // Invalid/expired JWT presented as X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, "Bearer invalid-m2m")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pulloutPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403));

        verifyNoInteractions(bookingService);
    }

    @Test
    void validDualJwtAndBackgroundReconcilerSucceedOnBookAndPullout() throws Exception {
        UUID bookingId1 = UUID.randomUUID();
        UUID bookingId2 = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // Facility manager + valid orchestrator Dual-JWT (bookedBy/pulloutBy omitted; actor derived from JWT sub)
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId1)
                        .with(facilityManagerJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId1)
                        .with(facilityManagerJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Shift change\"}"))
                .andExpect(status().isNoContent());

        ArgumentCaptor<SanitasPrincipal> fmBookPrincipal = ArgumentCaptor.forClass(SanitasPrincipal.class);
        verify(bookingService).bookCarer(fmBookPrincipal.capture(), eq(bookingId1), eq(carerId), isNull());
        assertEquals("fm-sub-1", fmBookPrincipal.getValue().auditActor());
        verify(bookingService).pulloutCarer(any(SanitasPrincipal.class), eq(bookingId1), eq(carerId), eq("Shift change"), isNull(), isNull());

        // Background reconciler (SCOPE_internal:reconcile) succeeds without X-Service-Authorization
        mockMvc.perform(post("/api/bookings/{id}/book", bookingId2)
                        .with(reconcilerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"spoofed-actor\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId2)
                        .with(reconcilerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Compensation\"}"))
                .andExpect(status().isNoContent());

        ArgumentCaptor<SanitasPrincipal> recBookPrincipal = ArgumentCaptor.forClass(SanitasPrincipal.class);
        verify(bookingService).bookCarer(recBookPrincipal.capture(), eq(bookingId2), eq(carerId), isNull());
        assertEquals("SYSTEM:booking-orchestration-reconciler", recBookPrincipal.getValue().auditActor());
        verify(bookingService).pulloutCarer(any(SanitasPrincipal.class), eq(bookingId2), eq(carerId), eq("Compensation"), isNull(), isNull());
    }

    @Test
    void bearerJwtAuthenticationConverterMapsRolesAndInternalScopesOnReadEndpoints() throws Exception {
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingService.getBookings(any(SanitasPrincipal.class), isNull(), eq(false), isNull(), eq(0), eq(20))).thenReturn(new PageResponse<>(
                List.of(BookingResponse.from(booking)), 0, 20, 1L, 1, true, true));

        when(jwtDecoder.decode("facility-manager-bearer"))
                .thenReturn(userJwt("facility-manager-bearer", SanitasJwtClaims.ROLE_FACILITY_MANAGER, null));
        when(jwtDecoder.decode("orchestrator-m2m-bearer"))
                .thenReturn(m2mJwt("orchestrator-m2m-bearer", SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE));

        mockMvc.perform(get("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer facility-manager-bearer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(booking.getId().toString()));

        // Bare unscoped M2M orchestrator token cannot list all bookings across tenants
        mockMvc.perform(get("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer orchestrator-m2m-bearer"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN));
    }

    @Test
    void percentEncodedInternalPathsAndHybridReconcilerTokensAreRejectedWithForbidden() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String bookPayload = "{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}";
        String pulloutPayload = "{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Shift change\",\"pulloutBy\":\"admin\"}";

        // Percent-encoded /b%6Fok and /pull%6Fut must NOT bypass Dual-JWT filter
        mockMvc.perform(post(java.net.URI.create("/api/bookings/" + bookingId + "/b%6Fok"))
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        mockMvc.perform(post(java.net.URI.create("/api/bookings/" + bookingId + "/pull%6Fut"))
                        .with(carerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pulloutPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Direct access to internal coordination endpoints is not permitted"));

        // User JWT carrying both roles and internal:reconcile must NOT bypass Dual-JWT
        Jwt hybridToken = Jwt.withTokenValue("hybrid-reconcile-user")
                .header("alg", "RS256")
                .subject("misconfigured-user")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .build();
        when(jwtDecoder.decode("hybrid-reconcile-user")).thenReturn(hybridToken);

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer hybrid-reconcile-user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Invalid service authorization token"));

        verifyNoInteractions(bookingService);

        // Positive control: the exact same percent-encoded paths reach the controller when a valid Dual-JWT is supplied
        mockMvc.perform(post(java.net.URI.create("/api/bookings/" + bookingId + "/b%6Fok"))
                        .with(orgAdminJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookPayload))
                .andExpect(status().isNoContent());

        mockMvc.perform(post(java.net.URI.create("/api/bookings/" + bookingId + "/pull%6Fut"))
                        .with(carerJwt())
                        .header(SanitasJwtClaims.SERVICE_AUTH_HEADER, VALID_M2M_HEADER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pulloutPayload))
                .andExpect(status().isNoContent());

        verify(bookingService).bookCarer(any(SanitasPrincipal.class), eq(bookingId), eq(carerId), isNull());
        verify(bookingService).pulloutCarer(any(SanitasPrincipal.class), eq(bookingId), eq(carerId), eq("Shift change"), isNull(), isNull());
    }

    @Test
    void domainForbiddenMapsToProblemDetail403AndCancelIgnoresSpoofedCancelledBy() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getBooking(any(SanitasPrincipal.class), eq(bookingId)))
                .thenThrow(new DomainForbiddenException("Caller is not authorised for this booking's facility"));

        mockMvc.perform(get("/api/bookings/{id}", bookingId)
                        .with(facilityManagerJwt()))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_FORBIDDEN))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Caller is not authorised for this booking's facility"));

        // Cancel succeeds without cancelledBy and passes authenticated JWT principal
        mockMvc.perform(post("/api/bookings/{id}/cancel", bookingId)
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cancellationReason\":\"Ward closed\"}"))
                .andExpect(status().isNoContent());

        ArgumentCaptor<SanitasPrincipal> cancelPrincipal = ArgumentCaptor.forClass(SanitasPrincipal.class);
        verify(bookingService).cancelBooking(cancelPrincipal.capture(), eq(bookingId), eq("Ward closed"));
        assertEquals("admin-sub-1", cancelPrincipal.getValue().auditActor());
    }

    @Test
    void carerBookingReadOmitsAuditActorFieldsWhileOrgAdminReceivesThem() throws Exception {
        Booking booking = new Booking(
                ORG_ID, FAC_ID, "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "admin-creator-sub");
        booking.setUpdatedBy("admin-editor-sub");
        booking.setBookedBy("fm-booker-sub");
        when(bookingService.getBooking(any(SanitasPrincipal.class), eq(booking.getId()))).thenReturn(booking);

        mockMvc.perform(get("/api/bookings/{id}", booking.getId())
                        .with(carerJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(booking.getId().toString()))
                .andExpect(jsonPath("$.createdBy").doesNotExist())
                .andExpect(jsonPath("$.updatedBy").doesNotExist())
                .andExpect(jsonPath("$.bookedBy").doesNotExist())
                .andExpect(jsonPath("$.cancelledBy").doesNotExist())
                .andExpect(jsonPath("$.completedBy").doesNotExist());

        mockMvc.perform(get("/api/bookings/{id}", booking.getId())
                        .with(orgAdminJwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdBy").value("admin-creator-sub"))
                .andExpect(jsonPath("$.updatedBy").value("admin-editor-sub"))
                .andExpect(jsonPath("$.bookedBy").value("fm-booker-sub"));
    }

    @Test
    void createBookingRejectsZonelessTimestampsAndNormalizesOffsetsToUtcInstant() throws Exception {
        UUID facilityId = UUID.randomUUID();

        // Zone-less LocalDateTime without Z or offset must fail closed with 400 Bad Request (#29)
        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T08:00:00",
                                  "endTime": "2027-05-01T16:00:00",
                                  "grade": "RN",
                                  "hourlyRate": 35.00,
                                  "location": "London",
                                  "requiredQualifications": ["BLS"]
                                }
                                """.formatted(facilityId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Numeric epoch values (e.g. Date.getTime() millis or integers 1/2) must also fail closed with 400
        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": 1777622400000,
                                  "endTime": 1777651200000,
                                  "grade": "RN",
                                  "hourlyRate": 35.00,
                                  "location": "London",
                                  "requiredQualifications": ["BLS"]
                                }
                                """.formatted(facilityId)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("startTime must be an ISO-8601 UTC or offset timestamp string (e.g. 2027-05-01T08:00:00Z)"));

        mockMvc.perform(put("/api/bookings/{id}", UUID.randomUUID())
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"startTime\":1,\"endTime\":2},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(bookingService);

        // Offset-aware BST (+01:00) timestamp normalizes cleanly to UTC Instant
        Booking created = new Booking(
                ORG_ID, facilityId, "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "admin-sub-1");
        when(bookingService.createBooking(
                any(), any(), eq(facilityId), eq("DAY"),
                eq(Instant.parse("2027-05-01T08:00:00Z")),
                eq(Instant.parse("2027-05-01T16:00:00Z")),
                eq("RN"), any(), eq("London"), any(), any(), any(), any()))
                .thenReturn(created);

        mockMvc.perform(post("/api/bookings")
                        .with(orgAdminJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T09:00:00+01:00",
                                  "endTime": "2027-05-01T17:00:00+01:00",
                                  "grade": "RN",
                                  "hourlyRate": 35.00,
                                  "location": "London",
                                  "requiredQualifications": ["BLS"]
                                }
                                """.formatted(facilityId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.startTime").value("2027-05-01T08:00:00Z"))
                .andExpect(jsonPath("$.endTime").value("2027-05-01T16:00:00Z"));
    }

    @Test
    void workedHoursAcceptsCarersAndRejectsLooselyTypedOrIncompleteBodies() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking booking = new Booking(UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingService.submitWorkedHours(any(SanitasPrincipal.class), eq(bookingId), any())).thenReturn(booking);
        String times = "\"actualStartTime\":\"2027-05-01T08:00:00Z\",\"actualEndTime\":\"2027-05-01T16:00:00Z\"";

        mockMvc.perform(post("/api/bookings/{id}/worked-hours", bookingId)
                        .with(carerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + times + ",\"breakMinutes\":30}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timesheetStatus").value("NONE"));

        for (String body : List.of(
                "{" + times + "}",
                "{" + times + ",\"breakMinutes\":30.5}",
                "{" + times + ",\"breakMinutes\":\"30\"}",
                "{" + times + ",\"breakMinutes\":-1}",
                "{\"actualStartTime\":1746086400,\"actualEndTime\":\"2027-05-01T16:00:00Z\",\"breakMinutes\":0}")) {
            mockMvc.perform(post("/api/bookings/{id}/worked-hours", bookingId)
                            .with(carerJwt())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post("/api/bookings/{id}/worked-hours", bookingId)
                        .with(reconcilerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + times + ",\"breakMinutes\":30}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/bookings/{id}/worked-hours", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + times + ",\"breakMinutes\":30}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void completionPassesOptionalAdjustmentsToTheService() throws Exception {
        UUID bookingId = UUID.randomUUID();
        Booking booking = new Booking(UUID.randomUUID(), "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingService.completeBooking(any(SanitasPrincipal.class), eq(bookingId), any(), any()))
                .thenReturn(booking);

        mockMvc.perform(post("/api/bookings/{id}/complete", bookingId)
                        .with(facilityManagerJwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"breakMinutes\":45,\"adjustmentReason\":\"Longer break\"}"))
                .andExpect(status().isOk());

        verify(bookingService).completeBooking(any(SanitasPrincipal.class), eq(bookingId),
                eq(new com.healthcare.staffing.booking.dto.TimesheetEntry(null, null, 45, null)),
                eq("Longer break"));
    }

    @Test
    void listRejectsUnknownStatusFilter() throws Exception {
        mockMvc.perform(get("/api/bookings").with(orgAdminJwt()).param("status", "DONE"))
                .andExpect(status().isBadRequest());
    }
}
