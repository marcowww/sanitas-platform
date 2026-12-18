package com.healthcare.staffing.orchestration.security;

/**
 * Provides the booking orchestrator's OAuth2 M2M service access token for
 * Dual-JWT outbound service-to-service authorization.
 */
public interface ServiceTokenProvider {

    /**
     * Acquires (or returns a cached) Bearer access token value for the orchestrator service identity.
     */
    String getOrchestratorToken();
}
