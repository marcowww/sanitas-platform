package com.healthcare.staffing.invitation.controller;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.BaseApiExceptionHandler;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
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

import java.util.Locale;

@RestControllerAdvice
public class InvitationApiExceptionHandler extends BaseApiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(InvitationApiExceptionHandler.class);

    private static final String DUPLICATE_PENDING_INDEX = "uq_invitations_pending_booking_carer";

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
        if (isDuplicatePendingInvitationViolation(ex)) {
            problem.setProperty("reasonCode", ConflictReasonCodes.DUPLICATE_PENDING_INVITATION);
        }
        return ApiProblemDetails.response(problem);
    }

    private static boolean isDuplicatePendingInvitationViolation(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 12) {
            String message = current.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains(DUPLICATE_PENDING_INDEX)) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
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
