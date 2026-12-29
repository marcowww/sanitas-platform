package com.healthcare.staffing.shared.error;

import com.healthcare.staffing.shared.logging.CorrelationIds;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shared RFC 9457 {@link ProblemDetail} builders and safe downstream error extraction.
 * All caller-facing error details are sanitized to avoid leaking PII, HTML, or stack traces.
 */
public final class ApiProblemDetails {

    public static final String TYPE_VALIDATION = "urn:sanitas:error:validation";
    public static final String TYPE_UNAUTHORIZED = "urn:sanitas:error:unauthorized";
    public static final String TYPE_FORBIDDEN = "urn:sanitas:error:forbidden";
    public static final String TYPE_NOT_FOUND = "urn:sanitas:error:not-found";
    public static final String TYPE_CONFLICT = "urn:sanitas:error:conflict";
    public static final String TYPE_METHOD_NOT_ALLOWED = "urn:sanitas:error:method-not-allowed";
    public static final String TYPE_SERVICE_UNAVAILABLE = "urn:sanitas:error:service-unavailable";
    public static final String TYPE_UPSTREAM_ERROR = "urn:sanitas:error:upstream-error";
    public static final String TYPE_ROLLBACK_FAILED = "urn:sanitas:error:orchestration-rollback-failed";
    public static final String TYPE_INTERNAL = "urn:sanitas:error:internal";

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final Pattern SAFE_REASON_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,63}$");

    private ApiProblemDetails() {
    }

    public record FieldValidationError(String field, String message) {
    }

    public static ProblemDetail create(
            HttpStatus status,
            String type,
            String title,
            String detail,
            String fallbackDetail,
            HttpServletRequest request) {
        String safeDetail = sanitizeDetail(detail, fallbackDetail, status.value());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, safeDetail);
        problem.setType(URI.create(type));
        problem.setTitle(title);
        if (request != null && request.getRequestURI() != null && !request.getRequestURI().isBlank()) {
            try {
                problem.setInstance(URI.create(request.getRequestURI()));
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed request URIs so error handling itself never throws
            }
        }
        problem.setProperty("timestamp", Instant.now().toString());
        problem.setProperty("correlationId", CorrelationIds.currentOrGenerate());
        return problem;
    }

    public static ResponseEntity<ProblemDetail> response(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    public static ResponseEntity<ProblemDetail> validationResponse(
            String detail,
            List<FieldValidationError> errors,
            HttpServletRequest request) {
        ProblemDetail problem = create(
                HttpStatus.BAD_REQUEST,
                TYPE_VALIDATION,
                "Validation Failed",
                detail,
                "Request validation failed",
                request);
        if (errors != null && !errors.isEmpty()) {
            problem.setProperty("errors", errors);
        }
        return response(problem);
    }

    /**
     * Extracts a safe, caller-facing error detail from a downstream HTTP response body.
     * Prefers RFC 9457 {@code detail} (or legacy {@code error}/{@code message}) JSON fields
     * before applying {@link CorrelationIds#sanitizeErrorDetail(String, int)}.
     */
    public static String extractDownstreamDetail(String rawBody, int statusCode) {
        if (rawBody != null) {
            String trimmed = rawBody.trim();
            if (trimmed.startsWith("{")) {
                try {
                    JsonNode root = JSON_MAPPER.readTree(trimmed);
                    if (root != null && root.isObject()) {
                        for (String field : List.of("detail", "error", "message", "title")) {
                            JsonNode candidate = root.get(field);
                            if (candidate != null && candidate.isString() && !candidate.asString().isBlank()) {
                                return CorrelationIds.sanitizeErrorDetail(candidate.asString(), statusCode);
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Fall back to plain-text sanitization below
                }
            }
        }
        return CorrelationIds.sanitizeErrorDetail(rawBody, statusCode);
    }

    /**
     * Extracts a validated, machine-readable {@code reasonCode} (uppercase ASCII identifier)
     * from a downstream RFC 9457 JSON response body, returning {@code null} if absent or unsafe.
     */
    public static String extractDownstreamReasonCode(String rawBody) {
        if (rawBody == null) {
            return null;
        }
        String trimmed = rawBody.trim();
        if (!trimmed.startsWith("{")) {
            return null;
        }
        try {
            JsonNode root = JSON_MAPPER.readTree(trimmed);
            if (root != null && root.isObject()) {
                JsonNode candidate = root.get("reasonCode");
                if (candidate != null && candidate.isString()) {
                    return sanitizeReasonCode(candidate.asString());
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    public static String sanitizeReasonCode(String rawReasonCode) {
        if (rawReasonCode == null) {
            return null;
        }
        String trimmed = rawReasonCode.trim();
        return SAFE_REASON_CODE_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    public static String sanitizeDetail(String rawDetail, String fallbackDetail, int statusCode) {
        if (rawDetail == null || rawDetail.isBlank()) {
            return fallbackDetail;
        }
        String sanitized = CorrelationIds.sanitizeErrorDetail(rawDetail, statusCode);
        if (sanitized.equals("HTTP " + statusCode)) {
            return fallbackDetail;
        }
        return sanitized;
    }
}
