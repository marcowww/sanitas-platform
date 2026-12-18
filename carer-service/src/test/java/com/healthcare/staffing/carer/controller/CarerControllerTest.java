package com.healthcare.staffing.carer.controller;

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
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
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

@WebMvcTest(CarerController.class)
class CarerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CarerService carerService;

    @Test
    void createCarerValidatesEmailRequiredFieldsAndStrictDistance() throws Exception {
        mockMvc.perform(post("/api/carers")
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
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"maxTravelDistance\":\"40\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("maxTravelDistance must be a JSON integer"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"updates\":{\"unknownField\":\"bad\"},\"updateReason\":\"test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown update field: unknownField"));

        mockMvc.perform(put("/api/carers/{id}", carerId)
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

        mockMvc.perform(get("/api/carers").param("page", "0").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(carer.getId().toString()))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10));

        when(carerService.getCarers(-1, 20))
                .thenThrow(new DomainValidationException("page must be greater than or equal to 0"));
        mockMvc.perform(get("/api/carers").param("page", "-1").param("size", "20"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("page must be greater than or equal to 0"));
    }

    @Test
    void blockAvailabilityRejectsInvalidTimeRangeAndReturnsBlockResponses() throws Exception {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}/availability/block", carerId)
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

        mockMvc.perform(get("/api/carers/{id}/availability/blocks", carerId))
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

    @Test
    void updateCarerStatusValidatesInputAndReturnsUpdatedStatus() throws Exception {
        UUID carerId = UUID.randomUUID();

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"missing status\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].message", hasItem("status is required")));

        mockMvc.perform(put("/api/carers/{id}/status", carerId)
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
}
