package com.healthcare.staffing.carer.controller;

import com.healthcare.staffing.carer.service.CarerService;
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
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CarerController.class)
class CarerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CarerService carerService;

    @Test
    void missingCarerReturnsProblemDetailNotFound() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(carerService.getCarer(carerId))
                .thenThrow(new ResourceNotFoundException("Carer not found: " + carerId));

        mockMvc.perform(get("/api/carers/{id}", carerId)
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
                .when(carerService).blockAvailability(any(), any(), any(), any(), any());

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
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
        when(carerService.updateCarer(any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"carers_email_key\" Detail: Key (email)=(private.nurse@example.test)"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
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

        mockMvc.perform(get("/api/carers/{id}", carerId))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.detail", not(containsString("447700900999"))));
    }
}
