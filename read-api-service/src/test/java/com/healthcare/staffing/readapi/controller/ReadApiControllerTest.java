package com.healthcare.staffing.readapi.controller;

import com.healthcare.staffing.readapi.service.ReadProjectionService;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.error.ApiProblemDetails;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ReadApiController.class)
class ReadApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReadProjectionService readProjectionService;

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
                carerId, "Synthetic", "Nurse", "eligible@example.test", "+440000000001",
                "London", "RN", List.of("BLS"), "CITIZEN", 50, 0.0, true);

        when(readProjectionService.getEligibleShiftsForCarer(carerId)).thenReturn(List.of(shift));
        when(readProjectionService.getEligibleCarersForShift(bookingId)).thenReturn(List.of(carer));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookingId").value(bookingId.toString()))
                .andExpect(jsonPath("$[0].hourlyRate").value(35.00));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].carerId").value(carerId.toString()))
                .andExpect(jsonPath("$[0].grade").value("RN"));
    }

    @Test
    void invalidUuidAndNegativeMaxDistanceReturnProblemDetailBadRequest() throws Exception {
        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", "not-a-uuid")
                        .header("X-Correlation-Id", "corr-read-400"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter 'carerId'"))
                .andExpect(jsonPath("$.correlationId").value("corr-read-400"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", UUID.randomUUID())
                        .param("maxDistance", "-10"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_VALIDATION))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("maxDistance must be a finite non-negative number"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts/location/{location}",
                        UUID.randomUUID(), "L".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("location must be at most 255 characters"));

        mockMvc.perform(get("/api/read/shift/{shiftId}/eligible-carers/grade/{grade}",
                        UUID.randomUUID(), "G".repeat(65)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("grade must be at most 64 characters"));
    }

    @Test
    void unexpectedProjectionErrorReturnsGenericInternalServerError() throws Exception {
        UUID carerId = UUID.randomUUID();
        when(readProjectionService.getEligibleShiftsForCarer(carerId))
                .thenThrow(new RuntimeException("Redis password error on internal.host"));

        mockMvc.perform(get("/api/read/carer/{carerId}/eligible-shifts", carerId))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ApiProblemDetails.TYPE_INTERNAL))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.detail", not(containsString("Redis password"))));
    }
}
