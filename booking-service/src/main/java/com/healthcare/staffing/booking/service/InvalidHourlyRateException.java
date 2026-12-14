package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.shared.error.DomainValidationException;

public class InvalidHourlyRateException extends DomainValidationException {
    public InvalidHourlyRateException(String message) {
        super(message);
    }

    public InvalidHourlyRateException(String message, Throwable cause) {
        super(message, cause);
    }
}
