package com.healthcare.staffing.booking.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidHourlyRateException extends IllegalArgumentException {
    public InvalidHourlyRateException(String message) {
        super(message);
    }

    public InvalidHourlyRateException(String message, Throwable cause) {
        super(message, cause);
    }
}
