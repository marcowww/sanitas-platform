package com.healthcare.staffing.invitation.security;

/**
 * Provides cached OAuth2 M2M service access tokens for outbound Dual-JWT invitation assignment
 * calls ({@code internal:invitation-assign}) to {@code booking-orchestration-service}.
 */
public interface InvitationServiceTokenProvider {

    /**
     * Acquires (or returns a cached) Bearer access token value carrying {@code internal:invitation-assign}.
     */
    String getInvitationAssignToken();
}
