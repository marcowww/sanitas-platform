package com.healthcare.staffing.shared.security;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes sanitized RFC 9457 {@code application/problem+json} responses for
 * Spring Security {@code 401 Unauthorized} and {@code 403 Forbidden} outcomes
 * without exposing JWTs, claims, or internal stack details.
 */
public class SanitasSecurityProblemHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException {
        writeProblem(
                request,
                response,
                HttpStatus.UNAUTHORIZED,
                ApiProblemDetails.TYPE_UNAUTHORIZED,
                "Unauthorized",
                "Authentication is required to access this resource");
    }

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException) throws IOException {
        writeProblem(
                request,
                response,
                HttpStatus.FORBIDDEN,
                ApiProblemDetails.TYPE_FORBIDDEN,
                "Forbidden",
                "Insufficient permissions to access this resource");
    }

    public static void writeForbidden(HttpServletRequest request, HttpServletResponse response, String detail)
            throws IOException {
        writeProblem(
                request,
                response,
                HttpStatus.FORBIDDEN,
                ApiProblemDetails.TYPE_FORBIDDEN,
                "Forbidden",
                detail);
    }

    private static void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpStatus status,
            String type,
            String title,
            String detail) throws IOException {
        String correlationId = CorrelationIds.currentOrGenerate();
        response.setHeader(CorrelationIds.HEADER_NAME, correlationId);
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);

        ProblemDetail problem = ApiProblemDetails.create(status, type, title, detail, detail, request);
        problem.setProperty("correlationId", correlationId);
        JSON_MAPPER.writeValue(response.getOutputStream(), toRfc9457Map(problem));
    }

    private static Map<String, Object> toRfc9457Map(ProblemDetail problem) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (problem.getType() != null) {
            body.put("type", problem.getType().toString());
        }
        if (problem.getTitle() != null) {
            body.put("title", problem.getTitle());
        }
        body.put("status", problem.getStatus());
        if (problem.getDetail() != null) {
            body.put("detail", problem.getDetail());
        }
        if (problem.getInstance() != null) {
            body.put("instance", problem.getInstance().toString());
        }
        if (problem.getProperties() != null) {
            body.putAll(problem.getProperties());
        }
        return body;
    }
}
