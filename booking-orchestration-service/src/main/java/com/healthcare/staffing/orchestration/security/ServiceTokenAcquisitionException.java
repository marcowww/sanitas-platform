package com.healthcare.staffing.orchestration.security;

import com.healthcare.staffing.shared.error.DownstreamServiceException;
import org.springframework.http.HttpStatus;

/**
 * Signals that acquiring the orchestrator's OAuth2 {@code client_credentials} M2M token
 * failed before any downstream HTTP request was sent.
 *
 * <p>Classified separately from downstream {@code booking-service} / {@code carer-service}
 * errors so identity-provider outages do not retry downstream writes, do not trip downstream
 * circuit breakers, and do not falsely report {@code outcome=UNKNOWN} when Phase 1 was never sent.
 */
public class ServiceTokenAcquisitionException extends DownstreamServiceException {

    public ServiceTokenAcquisitionException(String message, Throwable cause) {
        super(message, HttpStatus.SERVICE_UNAVAILABLE.value(), false, cause);
    }
}
