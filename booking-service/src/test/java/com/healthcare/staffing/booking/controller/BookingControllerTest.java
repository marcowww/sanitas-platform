package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.InvalidHourlyRateException;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doThrow;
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
    void invalidHourlyRateReturnsProblemDetailBadRequest() throws Exception {
        UUID bookingId = UUID.randomUUID();
        when(bookingService.updateBooking(any(), anyMap(), any()))
                .thenThrow(new InvalidHourlyRateException("hourlyRate must be a finite number with at most two decimal places"));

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
                .andExpect(jsonPath("$.detail").value("hourlyRate must be a finite number with at most two decimal places"))
                .andExpect(jsonPath("$.instance").value("/api/bookings/" + bookingId))
                .andExpect(jsonPath("$.correlationId").value("corr-web-123"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void replacesUnsafeOrMissingCorrelationIdHeaderWithGeneratedUuid() throws Exception {
        when(bookingService.updateBooking(any(), anyMap(), any()))
                .thenThrow(new InvalidHourlyRateException("invalid rate"));

        mockMvc.perform(put("/api/bookings/{id}", UUID.randomUUID())
                        .header("X-Correlation-Id", "bad value with spaces")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.501},\"modificationReason\":\"test\"}"))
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
                .when(bookingService).bookCarer(any(), any(), any());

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
                .when(bookingService).bookCarer(any(), any(), any());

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
}
