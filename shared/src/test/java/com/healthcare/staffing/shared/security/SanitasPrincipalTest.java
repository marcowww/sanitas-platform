package com.healthcare.staffing.shared.security;

import com.healthcare.staffing.shared.error.DomainForbiddenException;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SanitasPrincipalTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID FAC_2 = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID CARER_1 = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final UUID CARER_2 = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");

    @Test
    void parsesValidOrgAdminClaimsAndAuditActor() {
        Jwt jwt = jwtBuilder("user-admin-1")
                .claim("roles", List.of("ORG_ADMIN"))
                .claim("org_id", ORG_A.toString())
                .build();

        SanitasPrincipal principal = SanitasPrincipal.fromJwt(jwt);
        assertTrue(principal.isOrgAdmin());
        assertEquals(ORG_A, principal.requireOrgId());
        assertEquals("user-admin-1", principal.auditActor());
        assertDoesNotThrow(() -> principal.requireCanManageFacility(ORG_A, FAC_1));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanManageFacility(ORG_B, FAC_1));
    }

    @Test
    void enforcesFacilityManagerScopingWithinOrg() {
        Jwt jwt = jwtBuilder("user-fm-1")
                .claim("roles", List.of("FACILITY_MANAGER"))
                .claim("org_id", ORG_A.toString())
                .claim("facility_ids", List.of(FAC_1.toString()))
                .build();

        SanitasPrincipal principal = SanitasPrincipal.fromJwt(jwt);
        assertDoesNotThrow(() -> principal.requireCanManageFacility(ORG_A, FAC_1));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanManageFacility(ORG_A, FAC_2));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanManageFacility(ORG_B, FAC_1));
        assertDoesNotThrow(() -> principal.requireCanOrchestrateBookingForCarer(ORG_A, FAC_1, CARER_1));
        assertThrows(DomainForbiddenException.class,
                () -> principal.requireCanOrchestrateBookingForCarer(ORG_A, FAC_2, CARER_1));
    }

    @Test
    void rejectsFacilityManagerWithoutFacilityIdsFromManagingOrganisationOrCarers() {
        Jwt jwt = jwtBuilder("user-fm-no-fac")
                .claim("roles", List.of("FACILITY_MANAGER"))
                .claim("org_id", ORG_A.toString())
                .build();

        SanitasPrincipal principal = SanitasPrincipal.fromJwt(jwt);
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanManageOrganisation(ORG_A));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanAccessCarerRecord(CARER_1, ORG_A));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanManageFacility(ORG_A, FAC_1));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanInitiateCarerOperation(CARER_1));
    }

    @Test
    void enforcesCarerSelfScopingAndOrgScoping() {
        Jwt jwt = jwtBuilder("user-carer-1")
                .claim("roles", List.of("CARER"))
                .claim("org_id", ORG_A.toString())
                .claim("carer_id", CARER_1.toString())
                .build();

        SanitasPrincipal principal = SanitasPrincipal.fromJwt(jwt);
        assertDoesNotThrow(() -> principal.requireCanAccessCarerRecord(CARER_1, ORG_A));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanAccessCarerRecord(CARER_2, ORG_A));
        assertThrows(DomainForbiddenException.class, () -> principal.requireCanAccessCarerRecord(CARER_1, ORG_B));
        assertDoesNotThrow(() -> principal.requireCanOrchestrateBookingForCarer(ORG_A, FAC_1, CARER_1));
        assertThrows(DomainForbiddenException.class,
                () -> principal.requireCanOrchestrateBookingForCarer(ORG_A, FAC_1, CARER_2));
        assertThrows(DomainForbiddenException.class,
                () -> principal.requireCanOrchestrateBookingForCarer(ORG_B, FAC_1, CARER_1));
    }

    @Test
    void formatsSystemReconcilerActorAndRejectsHybridRoleTokens() {
        Jwt reconciler = jwtBuilder("booking-orchestration-reconciler")
                .claim("scope", "internal:reconcile")
                .claim("client_id", "booking-orchestration-reconciler")
                .build();
        SanitasPrincipal principal = SanitasPrincipal.fromJwt(reconciler);
        assertTrue(principal.isSystemReconciler());
        assertEquals("SYSTEM:booking-orchestration-reconciler", principal.auditActor());
        assertDoesNotThrow(() -> principal.requireCanOrchestrateBookingForCarer(ORG_B, FAC_2, CARER_2));
        assertDoesNotThrow(() -> principal.requireCanAccessCarerRecord(CARER_2, ORG_B));

        Jwt hybrid = jwtBuilder("bad-user")
                .claim("roles", List.of("ORG_ADMIN"))
                .claim("scope", "internal:reconcile")
                .claim("org_id", ORG_A.toString())
                .build();
        assertThrows(DomainForbiddenException.class, () -> SanitasPrincipal.fromJwt(hybrid));
    }

    @Test
    void failsClosedOnMalformedOrNilTenancyClaimsOrMissingSub() {
        Jwt badOrg = jwtBuilder("u1").claim("roles", List.of("ORG_ADMIN")).claim("org_id", "not-a-uuid").build();
        assertThrows(DomainForbiddenException.class, () -> SanitasPrincipal.fromJwt(badOrg));

        Jwt nilOrg = jwtBuilder("u1")
                .claim("roles", List.of("ORG_ADMIN"))
                .claim("org_id", SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID.toString())
                .build();
        assertThrows(DomainForbiddenException.class, () -> SanitasPrincipal.fromJwt(nilOrg));

        Jwt badFac = jwtBuilder("u1")
                .claim("roles", List.of("FACILITY_MANAGER"))
                .claim("org_id", ORG_A.toString())
                .claim("facility_ids", List.of("bad-uuid"))
                .build();
        assertThrows(DomainForbiddenException.class, () -> SanitasPrincipal.fromJwt(badFac));

        Jwt blankSub = jwtBuilder("   ").claim("roles", List.of("ORG_ADMIN")).claim("org_id", ORG_A.toString()).build();
        SanitasPrincipal principal = SanitasPrincipal.fromJwt(blankSub);
        assertThrows(DomainForbiddenException.class, principal::auditActor);
    }

    private static Jwt.Builder jwtBuilder(String sub) {
        return Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));
    }
}
