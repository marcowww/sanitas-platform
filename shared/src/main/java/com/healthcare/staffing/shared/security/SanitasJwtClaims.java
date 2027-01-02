package com.healthcare.staffing.shared.security;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Vendor-neutral Sanitas OIDC JWT claim, role, scope, and S2S header contract
 * defined in ADR-0001 (docs/adr/0001-service-boundaries-and-auth.md).
 */
public final class SanitasJwtClaims {

    public static final String SERVICE_AUTH_HEADER = "X-Service-Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    // Flat JWT claims
    public static final String CLAIM_ROLES = "roles";
    public static final String CLAIM_ORG_ID = "org_id";
    public static final String CLAIM_FACILITY_IDS = "facility_ids";
    public static final String CLAIM_CARER_ID = "carer_id";
    public static final String CLAIM_SCOPE = "scope";
    public static final String CLAIM_SCP = "scp";
    public static final String CLAIM_CLIENT_ID = "client_id";
    public static final String CLAIM_AZP = "azp";

    // Application roles
    public static final String ROLE_ORG_ADMIN = "ORG_ADMIN";
    public static final String ROLE_FACILITY_MANAGER = "FACILITY_MANAGER";
    public static final String ROLE_CARER = "CARER";
    public static final String ROLE_VERIFIER = "VERIFIER";

    // Internal M2M OAuth2 scopes
    public static final String SCOPE_INTERNAL_ORCHESTRATE = "internal:orchestrate";
    public static final String SCOPE_INTERNAL_RECONCILE = "internal:reconcile";
    public static final String SCOPE_INTERNAL_INVITATION_ASSIGN = "internal:invitation-assign";
    public static final String SCOPE_INTERNAL_INVITATION_LOCK = "internal:invitation-lock";

    public static final String AUTHORITY_SCOPE_ORCHESTRATE = "SCOPE_" + SCOPE_INTERNAL_ORCHESTRATE;
    public static final String AUTHORITY_SCOPE_RECONCILE = "SCOPE_" + SCOPE_INTERNAL_RECONCILE;
    public static final String AUTHORITY_SCOPE_INVITATION_ASSIGN = "SCOPE_" + SCOPE_INTERNAL_INVITATION_ASSIGN;
    public static final String AUTHORITY_SCOPE_INVITATION_LOCK = "SCOPE_" + SCOPE_INTERNAL_INVITATION_LOCK;

    private SanitasJwtClaims() {
    }

    public static Set<String> extractRoles(Jwt jwt) {
        Set<String> roles = new LinkedHashSet<>();
        if (jwt == null) {
            return roles;
        }
        Object rawRoles = jwt.getClaim(CLAIM_ROLES);
        if (rawRoles instanceof Collection<?> collection) {
            for (Object entry : collection) {
                if (entry instanceof String role && !role.isBlank()) {
                    roles.add(role.trim().toUpperCase());
                }
            }
        } else if (rawRoles instanceof String single && !single.isBlank()) {
            for (String token : single.split("[,\\s]+")) {
                if (!token.isBlank()) {
                    roles.add(token.trim().toUpperCase());
                }
            }
        }
        return roles;
    }

    public static Set<String> extractScopes(Jwt jwt) {
        Set<String> scopes = new LinkedHashSet<>();
        if (jwt == null) {
            return scopes;
        }
        addScopeClaim(jwt.getClaim(CLAIM_SCOPE), scopes);
        addScopeClaim(jwt.getClaim(CLAIM_SCP), scopes);
        return scopes;
    }

    public static boolean hasScope(Jwt jwt, String requiredScope) {
        return requiredScope != null && extractScopes(jwt).contains(requiredScope);
    }

    private static void addScopeClaim(Object rawClaim, Set<String> target) {
        if (rawClaim instanceof String scopeString && !scopeString.isBlank()) {
            for (String token : scopeString.trim().split("\\s+")) {
                if (!token.isBlank()) {
                    target.add(token);
                }
            }
        } else if (rawClaim instanceof Collection<?> collection) {
            for (Object entry : collection) {
                if (entry instanceof String scope && !scope.isBlank()) {
                    target.add(scope.trim());
                }
            }
        }
    }
}
