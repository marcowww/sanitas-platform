package com.healthcare.staffing.carer.controller;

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

import java.sql.SQLException;
import java.util.Locale;

@RestControllerAdvice
public class CarerApiExceptionHandler extends BaseApiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(CarerApiExceptionHandler.class);

    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    public ResponseEntity<ProblemDetail> handleOptimisticLockingFailure(
            Exception ex, HttpServletRequest request) {
        logger.warn("Optimistic locking conflict on {} {}", request.getMethod(), request.getRequestURI());
        String detail = "Carer was modified concurrently; please retry with the latest state";
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                detail,
                detail,
                request);
        return ApiProblemDetails.response(problem);
    }

    @ExceptionHandler({
            PessimisticLockingFailureException.class,
            PessimisticLockException.class,
            LockTimeoutException.class,
            QueryTimeoutException.class
    })
    public ResponseEntity<ProblemDetail> handlePessimisticLockingFailure(
            Exception ex, HttpServletRequest request) {
        logger.warn("Lock conflict or timeout on {} {}", request.getMethod(), request.getRequestURI());
        String detail = "Carer is locked by a concurrent operation; please retry";
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                detail,
                detail,
                request);
        return ApiProblemDetails.response(problem);
    }

    private static final String POSTGRES_EXCLUSION_VIOLATION_SQL_STATE = "23P01";
    private static final String OVERLAP_EXCLUSION_CONSTRAINT = "excl_carer_availability_blocks_no_overlap";

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrityViolation(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        logger.warn("Data integrity violation on {} {}", request.getMethod(), request.getRequestURI());
        boolean overlapConstraint = isAvailabilityOverlapExclusionViolation(ex);
        ProblemDetail problem = ApiProblemDetails.create(
                HttpStatus.CONFLICT,
                ApiProblemDetails.TYPE_CONFLICT,
                "Conflict",
                "Request conflicts with existing data constraints",
                "Request conflicts with existing data constraints",
                request);
        if (overlapConstraint) {
            problem.setProperty("reasonCode", ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP);
        }
        return ApiProblemDetails.response(problem);
    }

    private static boolean isAvailabilityOverlapExclusionViolation(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 12) {
            if (current instanceof SQLException sqlEx
                    && POSTGRES_EXCLUSION_VIOLATION_SQL_STATE.equals(sqlEx.getSQLState())) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains(OVERLAP_EXCLUSION_CONSTRAINT)) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }
}
