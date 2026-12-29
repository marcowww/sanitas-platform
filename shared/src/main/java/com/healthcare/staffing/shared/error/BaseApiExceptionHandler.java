package com.healthcare.staffing.shared.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Comparator;
import java.util.List;

/**
 * Shared base exception handler mapping domain, validation, HTTP binding, and downstream
 * orchestration failures to consistent RFC 9457 {@link ProblemDetail} responses without
 * exposing stack traces, SQL errors, or personal data.
 *
 * <p>Each HTTP service subclasses this type with {@code @RestControllerAdvice} inside its own
 * Spring component-scan package so {@code @WebMvcTest} and {@code @SpringBootTest} discover it
 * automatically.
 */
public abstract class BaseApiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(BaseApiExceptionHandler.class);

    @ExceptionHandler(DomainForbiddenException.class)
    public ResponseEntity<ProblemDetail> handleForbidden(
            DomainForbiddenException ex, HttpServletRequest request) {
        logger.warn("Access denied on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.FORBIDDEN,
                ApiProblemDetails.TYPE_FORBIDDEN,
                "Forbidden",
                ex.getMessage(),
                "Insufficient permissions to access this resource",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(
            ResourceNotFoundException ex, HttpServletRequest request) {
        logger.info("Resource not found on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.NOT_FOUND,
                ApiProblemDetails.TYPE_NOT_FOUND,
                "Resource Not Found",
                ex.getMessage(),
                "Requested resource was not found",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(DomainConflictException.class)
    public ResponseEntity<ProblemDetail> handleConflict(
            DomainConflictException ex, HttpServletRequest request) {
        logger.info("Domain conflict on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                ex.getMessage(),
                "Request conflicts with current resource state",
                request);
        String safeReasonCode = ApiProblemDetails.sanitizeReasonCode(ex.getReasonCode());
        if (safeReasonCode != null) {
            problem.setProperty("reasonCode", safeReasonCode);
        }
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(DomainValidationException.class)
    public ResponseEntity<ProblemDetail> handleDomainValidation(
            DomainValidationException ex, HttpServletRequest request) {
        logger.info("Domain validation failed on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.BAD_REQUEST,
                ApiProblemDetails.TYPE_VALIDATION,
                "Validation Failed",
                ex.getMessage(),
                "Request failed validation",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        logger.info("Bean validation failed on {} {} with {} error(s)",
                request.getMethod(), request.getRequestURI(), ex.getBindingResult().getErrorCount());
        List<ApiProblemDetails.FieldValidationError> errors = java.util.stream.Stream.concat(
                        ex.getBindingResult().getFieldErrors().stream()
                                .map(fe -> new ApiProblemDetails.FieldValidationError(
                                        fe.getField(),
                                        ApiProblemDetails.sanitizeDetail(fe.getDefaultMessage(), "Invalid value", 400))),
                        ex.getBindingResult().getGlobalErrors().stream()
                                .map(ge -> new ApiProblemDetails.FieldValidationError(
                                        ge.getObjectName(),
                                        ApiProblemDetails.sanitizeDetail(ge.getDefaultMessage(), "Invalid request", 400))))
                .sorted(Comparator.comparing(ApiProblemDetails.FieldValidationError::field)
                        .thenComparing(ApiProblemDetails.FieldValidationError::message))
                .toList();
        return ApiProblemDetails.validationResponse("Request validation failed", errors, request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException ex, HttpServletRequest request) {
        logger.info("Constraint violation on {} {}", request.getMethod(), request.getRequestURI());
        List<ApiProblemDetails.FieldValidationError> errors = ex.getConstraintViolations().stream()
                .map(cv -> new ApiProblemDetails.FieldValidationError(
                        cv.getPropertyPath() != null ? cv.getPropertyPath().toString() : "parameter",
                        ApiProblemDetails.sanitizeDetail(cv.getMessage(), "Invalid value", 400)))
                .sorted(Comparator.comparing(ApiProblemDetails.FieldValidationError::field)
                        .thenComparing(ApiProblemDetails.FieldValidationError::message))
                .toList();
        return ApiProblemDetails.validationResponse("Request validation failed", errors, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableMessage(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        logger.info("Unreadable request body on {} {}", request.getMethod(), request.getRequestURI());
        DomainValidationException validationCause = findDomainValidationCause(ex);
        if (validationCause != null) {
            ProblemDetail problem = ApiProblemDetails.create(
                    HttpStatus.BAD_REQUEST,
                    ApiProblemDetails.TYPE_VALIDATION,
                    "Validation Failed",
                    validationCause.getMessage(),
                    "Request failed validation",
                    request);
            return ApiProblemDetails.response(problem);
        }
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.BAD_REQUEST,
                ApiProblemDetails.TYPE_VALIDATION,
                "Malformed Request",
                "Malformed or unreadable JSON request body",
                "Malformed or unreadable JSON request body",
                request);
        return ApiProblemDetails.response(problem);
    }

    private static DomainValidationException findDomainValidationCause(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 10) {
            if (current instanceof DomainValidationException domainValidationException) {
                return domainValidationException;
            }
            current = current.getCause();
            depth++;
        }
        return null;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        String paramName = ex.getName() != null ? ex.getName() : "parameter";
        logger.info("Parameter type mismatch for '{}' on {} {}", paramName, request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.BAD_REQUEST,
                ApiProblemDetails.TYPE_VALIDATION,
                "Validation Failed",
                "Invalid value for parameter '" + paramName + "'",
                "Invalid request parameter",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> handleMissingParameter(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        String paramName = ex.getParameterName();
        logger.info("Missing required parameter '{}' on {} {}", paramName, request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.BAD_REQUEST,
                ApiProblemDetails.TYPE_VALIDATION,
                "Validation Failed",
                "Missing required parameter '" + paramName + "'",
                "Missing required request parameter",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResourceFound(
            NoResourceFoundException ex, HttpServletRequest request) {
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.NOT_FOUND,
                ApiProblemDetails.TYPE_NOT_FOUND,
                "Resource Not Found",
                "Endpoint not found",
                "Endpoint not found",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.METHOD_NOT_ALLOWED,
                ApiProblemDetails.TYPE_METHOD_NOT_ALLOWED,
                "Method Not Allowed",
                "HTTP method is not supported for this endpoint",
                "HTTP method is not supported for this endpoint",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(DownstreamServiceException.class)
    public ResponseEntity<ProblemDetail> handleDownstreamServiceException(
            DownstreamServiceException ex, HttpServletRequest request) {
        if (ex.isUnknownOutcome()) {
            logger.error("Downstream orchestration left unknown outcome on {} {}",
                    request.getMethod(), request.getRequestURI());
            ProblemDetail problem = ApiProblemDetails.create(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ApiProblemDetails.TYPE_ROLLBACK_FAILED,
                    "Manual Intervention Required",
                    ex.getMessage(),
                    "Operation failed and rollback failed. Manual intervention required.",
                    request);
            problem.setProperty("outcome", "UNKNOWN");
            return ApiProblemDetails.response(problem);
        }

        int code = ex.getStatusCode();
        HttpStatus status;
        String type;
        String title;
        String fallback;

        if (code == HttpStatus.FORBIDDEN.value()) {
            status = HttpStatus.FORBIDDEN;
            type = ApiProblemDetails.TYPE_FORBIDDEN;
            title = "Forbidden";
            fallback = "Insufficient permissions to access this resource";
        } else if (code == HttpStatus.UNAUTHORIZED.value()) {
            status = HttpStatus.UNAUTHORIZED;
            type = ApiProblemDetails.TYPE_UNAUTHORIZED;
            title = "Unauthorized";
            fallback = "Authentication is required to access this resource";
        } else if (code == HttpStatus.NOT_FOUND.value()) {
            status = HttpStatus.NOT_FOUND;
            type = ApiProblemDetails.TYPE_NOT_FOUND;
            title = "Resource Not Found";
            fallback = "Requested resource was not found";
        } else if (code == HttpStatus.CONFLICT.value()) {
            status = HttpStatus.CONFLICT;
            type = ApiProblemDetails.TYPE_CONFLICT;
            title = "Conflict";
            fallback = "Request conflicts with current resource state";
        } else if (code == HttpStatus.BAD_REQUEST.value() || code == 422) {
            status = HttpStatus.BAD_REQUEST;
            type = ApiProblemDetails.TYPE_VALIDATION;
            title = "Validation Failed";
            fallback = "Request failed validation";
        } else if (code == HttpStatus.SERVICE_UNAVAILABLE.value() || code == HttpStatus.GATEWAY_TIMEOUT.value()) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
            type = ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE;
            title = "Service Unavailable";
            fallback = "Dependent service is currently unavailable";
        } else {
            status = HttpStatus.BAD_GATEWAY;
            type = ApiProblemDetails.TYPE_UPSTREAM_ERROR;
            title = "Upstream Service Error";
            fallback = "Dependent service rejected the request";
        }

        logger.warn("Downstream failure mapped to HTTP {} on {} {}",
                status.value(), request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                status,
                type,
                title,
                ex.getMessage(),
                fallback,
                request);
        String safeReasonCode = ApiProblemDetails.sanitizeReasonCode(ex.getReasonCode());
        if (safeReasonCode != null) {
            problem.setProperty("reasonCode", safeReasonCode);
        }
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpectedException(
            Exception ex, HttpServletRequest request) {
        logger.error("Unhandled exception type={} on {} {}",
                ex.getClass().getSimpleName(), request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.INTERNAL_SERVER_ERROR,
                ApiProblemDetails.TYPE_INTERNAL,
                "Internal Server Error",
                "An unexpected internal error occurred",
                "An unexpected internal error occurred",
                request);
        return ApiProblemDetails.response(problem);
    }
}
