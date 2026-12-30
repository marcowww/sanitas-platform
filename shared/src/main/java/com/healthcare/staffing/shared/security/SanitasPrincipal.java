package com.healthcare.staffing.shared.security;

import com.healthcare.staffing.shared.error.DomainForbiddenException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Validated, immutable representation of an authenticated Sanitas OIDC JWT principal
 * (user or system M2M reconciler) used to enforce ADR-0001 resource ownership scoping
 * ({@code #25} / {@code PF-33}) and unspoofable audit actors ({@code #26} / {@code PF-34}).
 *
 * <p>All tenancy claim parsing fails closed: malformed or nil UUID claims throw
 * {@link DomainForbiddenException} rather than silently degrading to unscoped access.
 */
public final class SanitasPrincipal {

    /**
     * Sentinel UUID used strictly for legacy pre-tenancy Flyway backfills; never valid as a
     * caller tenancy claim.
     */
    public static final UUID LEGACY_UNSCOPED_TENANT_ID = new UUID(0L, 0L);

    private static final int MAX_ACTOR_LENGTH = 255;

    private final String subject;
    private final Set<String> roles;
    private final Set<String> scopes;
    private final UUID orgId;
    private final Set<UUID> facilityIds;
    private final UUID carerId;
    private final String clientId;

    private SanitasPrincipal(
            String subject,
            Set<String> roles,
            Set<String> scopes,
            UUID orgId,
            Set<UUID> facilityIds,
            UUID carerId,
            String clientId) {
        this.subject = subject;
        this.roles = Collections.unmodifiableSet(new LinkedHashSet<>(roles));
        this.scopes = Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        this.orgId = orgId;
        this.facilityIds = Collections.unmodifiableSet(new LinkedHashSet<>(facilityIds));
        this.carerId = carerId;
        this.clientId = clientId;
    }

    /**
     * Extracts and validates the current principal from Spring Security's {@link SecurityContextHolder}.
     */
    public static SanitasPrincipal current() {
        return fromAuthentication(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * Extracts and validates a {@link SanitasPrincipal} from an {@link Authentication}.
     */
    public static SanitasPrincipal fromAuthentication(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwtAuth) || jwtAuth.getToken() == null) {
            throw new DomainForbiddenException("Authenticated JWT principal is required");
        }
        return fromJwt(jwtAuth.getToken());
    }

    /**
     * Extracts and validates a {@link SanitasPrincipal} directly from a verified {@link Jwt}.
     */
    public static SanitasPrincipal fromJwt(Jwt jwt) {
        if (jwt == null) {
            throw new DomainForbiddenException("Authenticated JWT principal is required");
        }

        Set<String> roles = SanitasJwtClaims.extractRoles(jwt);
        Set<String> scopes = SanitasJwtClaims.extractScopes(jwt);
        if ((scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                || scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
                || scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK))
                && !roles.isEmpty()) {
            throw new DomainForbiddenException("Invalid service authorization token");
        }

        UUID orgId = parseOptionalUuidClaim(jwt.getClaim(SanitasJwtClaims.CLAIM_ORG_ID), SanitasJwtClaims.CLAIM_ORG_ID);
        Set<UUID> facilityIds = parseOptionalUuidSetClaim(
                jwt.getClaim(SanitasJwtClaims.CLAIM_FACILITY_IDS), SanitasJwtClaims.CLAIM_FACILITY_IDS);
        UUID carerId = parseOptionalUuidClaim(jwt.getClaim(SanitasJwtClaims.CLAIM_CARER_ID), SanitasJwtClaims.CLAIM_CARER_ID);

        String subject = normalizeBlankToNull(jwt.getSubject());
        String clientId = extractClientId(jwt);

        return new SanitasPrincipal(subject, roles, scopes, orgId, facilityIds, carerId, clientId);
    }

    public String subject() {
        return subject;
    }

    public Set<String> roles() {
        return roles;
    }

    public Set<String> scopes() {
        return scopes;
    }

    public UUID orgId() {
        return orgId;
    }

    public Set<UUID> facilityIds() {
        return facilityIds;
    }

    public UUID carerId() {
        return carerId;
    }

    public String clientId() {
        return clientId;
    }

    public boolean isSystemReconciler() {
        return scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE) && roles.isEmpty();
    }

    public boolean isSystemOrchestrator() {
        return scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_ORCHESTRATE) && roles.isEmpty();
    }

    public boolean isSystemInvitationService() {
        return (scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_ASSIGN)
                || scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK))
                && roles.isEmpty();
    }

    public boolean isSystemInvitationLocker() {
        return scopes.contains(SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK) && roles.isEmpty();
    }

    public boolean isOrgAdmin() {
        return roles.contains(SanitasJwtClaims.ROLE_ORG_ADMIN);
    }

    public boolean isFacilityManager() {
        return roles.contains(SanitasJwtClaims.ROLE_FACILITY_MANAGER);
    }

    public boolean isCarer() {
        return roles.contains(SanitasJwtClaims.ROLE_CARER);
    }

    public UUID requireOrgId() {
        if (orgId == null) {
            throw new DomainForbiddenException("Caller is missing required org_id tenancy claim");
        }
        return orgId;
    }

    public Set<UUID> requireFacilityIds() {
        if (facilityIds.isEmpty()) {
            throw new DomainForbiddenException("Caller is missing required facility_ids tenancy claim");
        }
        return facilityIds;
    }

    public UUID requireCarerId() {
        if (carerId == null) {
            throw new DomainForbiddenException("Caller is missing required carer_id claim");
        }
        return carerId;
    }

    /**
     * Returns the unspoofable audit actor identifier per ADR-0001 and PF-34 (#26):
     * {@code SYSTEM:<client_id>} for system M2M tokens, or {@code jwt.sub} for human callers.
     */
    public String auditActor() {
        if (isSystemReconciler() || isSystemOrchestrator() || isSystemInvitationService()) {
            String serviceId = clientId != null ? clientId : subject;
            if (serviceId == null) {
                throw new DomainForbiddenException("Service token is missing client_id and sub claims");
            }
            String actor = "SYSTEM:" + serviceId;
            if (actor.length() > MAX_ACTOR_LENGTH) {
                throw new DomainForbiddenException("Service actor identifier exceeds maximum length");
            }
            return actor;
        }
        if (subject == null) {
            throw new DomainForbiddenException("Authenticated caller is missing required sub claim");
        }
        if (subject.length() > MAX_ACTOR_LENGTH) {
            throw new DomainForbiddenException("Authenticated caller sub claim exceeds maximum length");
        }
        return subject;
    }

    /**
     * Resolves the authoritative organisation ID for a create operation. If the caller passes an
     * explicit organisationId, it must match their {@code org_id} claim.
     */
    public UUID resolveOrganisationIdForWrite(UUID requestedOrganisationId) {
        UUID callerOrgId = requireOrgId();
        if (requestedOrganisationId != null && !callerOrgId.equals(requestedOrganisationId)) {
            throw new DomainForbiddenException("Caller is not authorised for the requested organisation");
        }
        return callerOrgId;
    }

    /**
     * Verifies the caller is an {@code ORG_ADMIN} for the organisation or a
     * {@code FACILITY_MANAGER} authorised for the specific facility within that organisation.
     */
    public void requireCanManageFacility(UUID targetOrganisationId, UUID targetFacilityId) {
        UUID callerOrgId = requireOrgId();
        if (targetOrganisationId == null || !callerOrgId.equals(targetOrganisationId)) {
            throw new DomainForbiddenException("Caller is not authorised for this organisation");
        }
        if (isOrgAdmin()) {
            return;
        }
        if (isFacilityManager()) {
            Set<UUID> allowedFacilities = requireFacilityIds();
            if (targetFacilityId == null || !allowedFacilities.contains(targetFacilityId)) {
                throw new DomainForbiddenException("Caller is not authorised for this facility");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to manage facility resources");
    }

    /**
     * Verifies the caller can access organisation-level administrative resources (such as carer
     * management within the organisation). Facility managers must carry non-empty {@code facility_ids}.
     */
    public void requireCanManageOrganisation(UUID targetOrganisationId) {
        UUID callerOrgId = requireOrgId();
        if (targetOrganisationId == null || !callerOrgId.equals(targetOrganisationId)) {
            throw new DomainForbiddenException("Caller is not authorised for this organisation");
        }
        if (isOrgAdmin()) {
            return;
        }
        if (isFacilityManager()) {
            requireFacilityIds();
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to manage organisation resources");
    }

    /**
     * Verifies a {@code CARER} caller (without admin/manager roles) only targets their own
     * {@code carer_id} claim. Callers with {@code ORG_ADMIN} or {@code FACILITY_MANAGER} roles
     * still require a valid {@code org_id} (and {@code facility_ids} for facility managers).
     */
    public void requireCanInitiateCarerOperation(UUID targetCarerId) {
        if (isSystemReconciler()) {
            return;
        }
        requireOrgId();
        if (isOrgAdmin()) {
            return;
        }
        if (isFacilityManager()) {
            requireFacilityIds();
            return;
        }
        if (isCarer()) {
            UUID callerCarerId = requireCarerId();
            if (targetCarerId == null || !callerCarerId.equals(targetCarerId)) {
                throw new DomainForbiddenException("Carer caller can only act on their own carer record");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions for carer operation");
    }

    /**
     * Verifies the caller may access or mutate an existing carer record owned by {@code carerOrganisationId}.
     */
    public void requireCanAccessCarerRecord(UUID targetCarerId, UUID carerOrganisationId) {
        if (isSystemReconciler()) {
            return;
        }
        UUID callerOrgId = requireOrgId();
        if (isOrgAdmin()) {
            if (carerOrganisationId == null || !callerOrgId.equals(carerOrganisationId)) {
                throw new DomainForbiddenException("Caller is not authorised for this carer's organisation");
            }
            return;
        }
        if (isFacilityManager()) {
            requireFacilityIds();
            if (carerOrganisationId == null || !callerOrgId.equals(carerOrganisationId)) {
                throw new DomainForbiddenException("Caller is not authorised for this carer's organisation");
            }
            return;
        }
        if (isCarer()) {
            UUID callerCarerId = requireCarerId();
            if (targetCarerId == null || !callerCarerId.equals(targetCarerId)) {
                throw new DomainForbiddenException("Carer caller can only access their own record");
            }
            if (carerOrganisationId == null || !callerOrgId.equals(carerOrganisationId)) {
                throw new DomainForbiddenException("Caller is not authorised for this carer's organisation");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to access carer record");
    }

    /**
     * Verifies the caller may perform an orchestrated booking assignment or pullout on a booking
     * owned by {@code bookingOrganisationId}/{@code bookingFacilityId} for {@code targetCarerId}.
     */
    public void requireCanOrchestrateBookingForCarer(
            UUID bookingOrganisationId, UUID bookingFacilityId, UUID targetCarerId) {
        if (isSystemReconciler()) {
            return;
        }
        UUID callerOrgId = requireOrgId();
        if (bookingOrganisationId == null || !callerOrgId.equals(bookingOrganisationId)) {
            throw new DomainForbiddenException("Caller is not authorised for this booking's organisation");
        }
        if (isOrgAdmin()) {
            return;
        }
        if (isFacilityManager()) {
            Set<UUID> allowedFacilities = requireFacilityIds();
            if (bookingFacilityId == null || !allowedFacilities.contains(bookingFacilityId)) {
                throw new DomainForbiddenException("Caller is not authorised for this booking's facility");
            }
            return;
        }
        if (isCarer()) {
            UUID callerCarerId = requireCarerId();
            if (targetCarerId == null || !callerCarerId.equals(targetCarerId)) {
                throw new DomainForbiddenException("Carer caller can only assign or remove themselves");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to modify booking assignment");
    }

    private static String extractClientId(Jwt jwt) {
        String clientId = normalizeBlankToNull(jwt.getClaimAsString(SanitasJwtClaims.CLAIM_CLIENT_ID));
        if (clientId != null) {
            return clientId;
        }
        return normalizeBlankToNull(jwt.getClaimAsString(SanitasJwtClaims.CLAIM_AZP));
    }

    private static UUID parseOptionalUuidClaim(Object rawValue, String claimName) {
        if (rawValue == null) {
            return null;
        }
        if (!(rawValue instanceof String str) || str.isBlank()) {
            throw new DomainForbiddenException("Malformed " + claimName + " tenancy claim");
        }
        return parseNonNilUuid(str.trim(), claimName);
    }

    private static Set<UUID> parseOptionalUuidSetClaim(Object rawValue, String claimName) {
        if (rawValue == null) {
            return Set.of();
        }
        Set<UUID> parsed = new LinkedHashSet<>();
        if (rawValue instanceof Collection<?> collection) {
            for (Object entry : collection) {
                if (!(entry instanceof String str) || str.isBlank()) {
                    throw new DomainForbiddenException("Malformed " + claimName + " tenancy claim");
                }
                parsed.add(parseNonNilUuid(str.trim(), claimName));
            }
            return parsed;
        }
        if (rawValue instanceof String single) {
            if (single.isBlank()) {
                return Set.of();
            }
            for (String token : single.split("[,\\s]+")) {
                if (!token.isBlank()) {
                    parsed.add(parseNonNilUuid(token.trim(), claimName));
                }
            }
            return parsed;
        }
        throw new DomainForbiddenException("Malformed " + claimName + " tenancy claim");
    }

    private static UUID parseNonNilUuid(String raw, String claimName) {
        UUID parsed;
        try {
            parsed = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new DomainForbiddenException("Malformed " + claimName + " tenancy claim", e);
        }
        if (LEGACY_UNSCOPED_TENANT_ID.equals(parsed)) {
            throw new DomainForbiddenException("Invalid " + claimName + " tenancy claim");
        }
        return parsed;
    }

    private static String normalizeBlankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
