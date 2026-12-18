package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.InvalidHourlyRateException;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BookingController.class)
class BookingControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BookingService bookingService;

    @Test
    void createBookingValidatesRequiredFieldsTimeRangeAndStrictRate() throws Exception {
        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T16:00:00",
                                  "endTime": "2027-05-01T08:00:00",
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
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "facilityId": "%s",
                                  "shift": "DAY",
                                  "startTime": "2027-05-01T08:00:00",
                                  "endTime": "2027-05-01T16:00:00",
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
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", "ICU", List.of("BLS"));
        when(bookingService.createBooking(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(created);

        mockMvc.perform(post("/api/bookings")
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
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":\"27.50\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("hourlyRate must be a JSON number"));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"unknownField\":\"bad\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Unknown update field: unknownField"));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"shift\":\"   \"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(greaterThanOrEqualTo(1))));

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"shift\":\"\\u2003\",\"specialRequirements\":\"" + "x".repeat(256) + "\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("shift must not be blank")))
                .andExpect(jsonPath("$.errors[*].message", hasItem("specialRequirements must be at most 255 characters")));

        verifyNoInteractions(bookingService);

        Booking updated = new Booking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("27.50"), "Ward A\nWing B", null, List.of("BLS"));
        when(bookingService.updateBooking(eq(bookingId), any(BookingUpdates.class), any())).thenReturn(updated);

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.500,\"location\":\"Ward A\\nWing B\"},\"modificationReason\":\"test\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hourlyRate").value(27.50));
    }

    @Test
    void updateBookingValidatesTimeRangeAndCompleteEndpointHandlesStateTransitions() throws Exception {
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/bookings/{id}", bookingId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "updates": {
                                    "startTime": "2027-05-01T16:00:00",
                                    "endTime": "2027-05-01T08:00:00"
                                  },
                                  "modificationReason": "bad range"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].message", hasItem("endTime must be after startTime")));

        Booking completed = new Booking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        completed.setId(bookingId);
        completed.setAssignedCarerId(UUID.randomUUID());
        completed.setStatus(Booking.BookingStatus.COMPLETED);
        when(bookingService.completeBooking(bookingId)).thenReturn(completed);

        mockMvc.perform(post("/api/bookings/{id}/complete", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        UUID openId = UUID.randomUUID();
        when(bookingService.completeBooking(openId))
                .thenThrow(new DomainConflictException("Only BOOKED bookings can be marked COMPLETED (current status: OPEN)"));
        mockMvc.perform(post("/api/bookings/{id}/complete", openId))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void getAllBookingsReturnsPaginatedResponseAndValidatesBounds() throws Exception {
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingService.getBookings(0, 10)).thenReturn(new PageResponse<>(
                List.of(BookingResponse.from(booking)), 0, 10, 1L, 1, true, true));

        mockMvc.perform(get("/api/bookings").param("page", "0").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(booking.getId().toString()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true));

        when(bookingService.getBookings(0, 101))
                .thenThrow(new DomainValidationException("size must be between 1 and 100"));
        mockMvc.perform(get("/api/bookings").param("page", "0").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("size must be between 1 and 100"));
    }

    @Test
    void replacesUnsafeOrMissingCorrelationIdHeaderWithGeneratedUuid() throws Exception {
        when(bookingService.updateBooking(any(), any(BookingUpdates.class), any()))
                .thenThrow(new InvalidHourlyRateException("invalid rate"));

        mockMvc.perform(put("/api/bookings/{id}", UUID.randomUUID())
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
        when(bookingService.getBooking(bookingId))
                .thenThrow(new ResourceNotFoundException("Booking not found: " + bookingId));

        mockMvc.perform(get("/api/bookings/{id}", bookingId)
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
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-valid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Malformed or unreadable JSON request body"));

        mockMvc.perform(get("/api/bookings/{id}", "secret.email@example.test"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter 'bookingId'"))
                .andExpect(jsonPath("$.detail", not(containsString("secret.email@example.test"))));
    }

    @Test
    void unexpectedExceptionReturnsGenericInternalServerErrorWithoutLeakingDetails() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.getBooking(bookingId))
                .thenThrow(new IllegalStateException("JDBC connection failed for secret.user@example.test"));

        mockMvc.perform(get("/api/bookings/{id}", bookingId))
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
                        .header(IdempotencyKeys.HEADER_NAME, "saga-1:book")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"orchestrator\"}"))
                .andExpect(status().isNoContent());

        verify(bookingService).bookCarer(bookingId, carerId, "orchestrator", "saga-1:book");

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .header(IdempotencyKeys.HEADER_NAME, "saga-1:pullout")
                        .header(IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, "saga-1:book")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"Compensation\",\"pulloutBy\":\"orchestrator\"}"))
                .andExpect(status().isNoContent());

        verify(bookingService).pulloutCarer(
                bookingId, carerId, "Compensation", "orchestrator", "saga-1:pullout", "saga-1:book");
    }

    @Test
    void malformedIdempotencyKeyOrAssignmentTokenReturnsProblemDetailBadRequest() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .header(IdempotencyKeys.HEADER_NAME, "bad key with spaces")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        mockMvc.perform(post("/api/bookings/{id}/book", bookingId)
                        .header(IdempotencyKeys.HEADER_NAME, "a".repeat(129))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"bookedBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
                        .header(IdempotencyKeys.HEADER_NAME, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carerId\":\"" + carerId + "\",\"pulloutReason\":\"reason\",\"pulloutBy\":\"admin\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail", containsString(IdempotencyKeys.HEADER_NAME)));

        mockMvc.perform(post("/api/bookings/{id}/pullout", bookingId)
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
}
