package com.healthcare.staffing.invitation.security;

/**
 * Provides cached OAuth2 M2M service access tokens for outbound calls from {@code invitation-service}:
 * <ul>
 *   <li>{@code internal:invitation-assign} for Dual-JWT assignment calls to {@code booking-orchestration-service}</li>
 *   <li>{@code internal:invitation-lock} for Dual-JWT and M2M-only lock calls to {@code booking-service}</li>
 * </ul>
 */
public interface InvitationServiceTokenProvider {

    /**
     * Acquires (or returns a cached) Bearer access token value carrying {@code internal:invitation-assign}.
     */
    String getInvitationAssignToken();

    /**
     * Acquires (or returns a cached) Bearer access token value carrying {@code internal:invitation-lock}.
     */
    String getInvitationLockToken();
}
