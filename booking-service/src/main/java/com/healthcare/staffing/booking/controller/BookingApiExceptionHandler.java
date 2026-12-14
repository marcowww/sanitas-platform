package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.shared.error.ApiProblemDetails;
import com.healthcare.staffing.shared.error.BaseApiExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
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
}
