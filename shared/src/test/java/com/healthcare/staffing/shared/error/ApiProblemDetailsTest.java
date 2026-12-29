package com.healthcare.staffing.shared.error;

import com.healthcare.staffing.shared.logging.CorrelationIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ApiProblemDetailsTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void extractDownstreamDetailPrefersRfc9457DetailAndRedactsPii() {
        UUID carerId = UUID.randomUUID();
        String body = """
                {
                  "type": "urn:sanitas:error:conflict",
                  "title": "Conflict",
                  "status": 409,
                  "detail": "Carer %s (nurse@example.test / +447700900123) has overlapping availability blocks"
                }
                """.formatted(carerId);

        String extracted = ApiProblemDetails.extractDownstreamDetail(body, 409);

        assertTrue(extracted.contains(carerId.toString()));
        assertTrue(extracted.contains("overlapping availability blocks"));
        assertFalse(extracted.contains("nurse@example.test"));
        assertFalse(extracted.contains("447700900123"));
        assertTrue(extracted.contains("[REDACTED_EMAIL]"));
        assertTrue(extracted.contains("[REDACTED_PHONE]"));
    }

    @Test
    void extractDownstreamDetailFallsBackCleanlyForPlainTextAndHtml() {
        assertEquals("Booking is not available for assignment",
                ApiProblemDetails.extractDownstreamDetail("Booking is not available for assignment", 409));
        assertEquals("HTTP 502",
                ApiProblemDetails.extractDownstreamDetail("<html><body>502 Bad Gateway</body></html>", 502));
        assertEquals("HTTP 500",
                ApiProblemDetails.extractDownstreamDetail("", 500));
    }

    @Test
    void createAttachesCorrelationIdTimestampAndFallbackDetail() {
        MDC.put(CorrelationIds.MDC_KEY, "corr-problem-42");

        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.NOT_FOUND,
                ApiProblemDetails.TYPE_NOT_FOUND,
                "Resource Not Found",
                "   ",
                "Requested resource was not found",
                null);

        assertEquals(404, problem.getStatus());
        assertEquals("Resource Not Found", problem.getTitle());
        assertEquals("Requested resource was not found", problem.getDetail());
        assertEquals(ApiProblemDetails.TYPE_NOT_FOUND, problem.getType().toString());
        assertNotNull(problem.getProperties());
        assertEquals("corr-problem-42", problem.getProperties().get("correlationId"));
        assertNotNull(problem.getProperties().get("timestamp"));
    }

    @Test
    void extractDownstreamReasonCodeAcceptsSafeCodesAndRejectsUnsafeValues() {
        assertEquals(
                ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED,
                ApiProblemDetails.extractDownstreamReasonCode(
                        "{\"status\":409,\"reasonCode\":\"TIMESHEET_ALREADY_SUBMITTED\",\"detail\":\"Locked\"}"));
        assertEquals(
                ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                ApiProblemDetails.extractDownstreamReasonCode(
                        "{\"status\":409,\"reasonCode\":\"CARER_UNAVAILABLE_OVERLAP\"}"));
        assertNull(ApiProblemDetails.extractDownstreamReasonCode("{\"status\":409,\"reasonCode\":\"invalid lower\"}"));
        assertNull(ApiProblemDetails.extractDownstreamReasonCode("{\"status\":409,\"reasonCode\":\"nurse@example.test\"}"));
        assertNull(ApiProblemDetails.extractDownstreamReasonCode("plain text body"));
    }

    @Test
    void baseApiExceptionHandlerIncludesReasonCodeOnConflictAndDownstreamExceptions() {
        BaseApiExceptionHandler handler = new BaseApiExceptionHandler() {
        };
        var req = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/invitations");

        var conflictWithReason = handler.handleConflict(
                DomainConflictException.withReasonCode(ConflictReasonCodes.SHIFT_NOT_OPEN, "Shift is not OPEN"),
                req);
        assertEquals(409, conflictWithReason.getStatusCode().value());
        assertEquals(ConflictReasonCodes.SHIFT_NOT_OPEN,
                conflictWithReason.getBody().getProperties().get("reasonCode"));

        var conflictWithoutReason = handler.handleConflict(new DomainConflictException("Generic conflict"), req);
        assertEquals(409, conflictWithoutReason.getStatusCode().value());
        assertNull(conflictWithoutReason.getBody().getProperties().get("reasonCode"));

        var downstreamConflict = handler.handleDownstreamServiceException(
                new DownstreamServiceException(
                        "Carer has overlapping shift",
                        409,
                        false,
                        ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                        null),
                req);
        assertEquals(409, downstreamConflict.getStatusCode().value());
        assertEquals(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                downstreamConflict.getBody().getProperties().get("reasonCode"));
    }
}
