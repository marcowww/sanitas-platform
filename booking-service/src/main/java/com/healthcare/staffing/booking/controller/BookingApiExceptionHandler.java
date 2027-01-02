package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.BaseApiExceptionHandler;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class BookingApiExceptionHandler extends BaseApiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(BookingApiExceptionHandler.class);

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrityViolation(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        logger.warn("Data integrity violation on {} {}", request.getMethod(), request.getRequestURI());
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                "Request conflicts with existing data constraints",
                "Request conflicts with existing data constraints",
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
                "Booking was modified concurrently; please retry with the latest state",
                "Booking was modified concurrently; please retry with the latest state",
                request);
        return ApiProblemDetails.response(problem);
    }

    /**
     * Nothing was changed, but it says nothing about the booking either. So this is a 503 and not a 409,
     * which callers take as a final answer: the orchestrator would stop undoing a booking it isn't sure of.
     */
    @ExceptionHandler({
            PessimisticLockingFailureException.class,
            PessimisticLockException.class,
            LockTimeoutException.class,
            QueryTimeoutException.class
    })
    public ResponseEntity<ProblemDetail> handlePessimisticLockingFailure(
            Exception ex, HttpServletRequest request) {
        logger.warn("Lock conflict or timeout on {} {}", request.getMethod(), request.getRequestURI());
        String detail = "Booking is locked by a concurrent operation; please retry";
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.SERVICE_UNAVAILABLE,
                ApiProblemDetails.TYPE_SERVICE_UNAVAILABLE,
                "Service Unavailable",
                detail,
                detail,
                request);
        problem.setProperty("reasonCode", ConflictReasonCodes.TRY_AGAIN_SHORTLY);
        return ApiProblemDetails.response(problem);
    }
}
