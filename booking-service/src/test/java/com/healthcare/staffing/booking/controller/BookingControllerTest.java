package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.InvalidHourlyRateException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BookingController.class)
class BookingControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BookingService bookingService;

    @Test
    void invalidHourlyRateReturnsBadRequest() throws Exception {
        when(bookingService.updateBooking(any(), anyMap(), any()))
                .thenThrow(new InvalidHourlyRateException("invalid rate"));

        mockMvc.perform(put("/api/bookings/{id}", UUID.randomUUID())
                        .header("X-Correlation-Id", "corr-web-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"hourlyRate\":27.501},\"modificationReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("X-Correlation-Id", "corr-web-123"));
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
                .andExpect(header().string("X-Correlation-Id",
                        matchesPattern("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")));
    }
}
