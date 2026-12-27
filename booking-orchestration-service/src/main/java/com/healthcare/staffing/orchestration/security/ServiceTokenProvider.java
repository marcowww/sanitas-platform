package com.healthcare.staffing.orchestration.security;

/**
 * Provides OAuth2 M2M service access tokens for outbound Dual-JWT orchestration
 * ({@code internal:orchestrate}) and system-credential rollback compensation
 * ({@code internal:reconcile}).
 */
public interface ServiceTokenProvider {

    /**
     * Acquires (or returns a cached) Bearer access token value for the orchestrator service identity
     * ({@code internal:orchestrate}).
     */
    String getOrchestratorToken();

    /**
     * Acquires (or returns a cached) Bearer access token value for the system reconciler identity
     * ({@code internal:reconcile}) used on compensation and cleanup paths.
     */
    String getReconcilerToken();
}
