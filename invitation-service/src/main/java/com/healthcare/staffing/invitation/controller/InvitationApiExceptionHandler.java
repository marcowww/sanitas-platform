package com.healthcare.staffing.invitation.controller;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.BaseApiExceptionHandler;
import jakarta.persistence.OptimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class InvitationApiExceptionHandler extends BaseApiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(InvitationApiExceptionHandler.class);

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrityViolation(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        logger.warn("Data integrity violation on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                "Request conflicts with existing invitation constraints",
                "Request conflicts with existing invitation constraints",
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    public ResponseEntity<ProblemDetail> handleOptimisticLockingFailure(
            Exception ex, HttpServletRequest request) {
        logger.warn("Optimistic locking conflict on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                "Invitation was modified concurrently; please retry with the latest state",
                "Invitation was modified concurrently; please retry with the latest state",
                request);
        return ApiProblemDetails.response(problem);
    }
}
