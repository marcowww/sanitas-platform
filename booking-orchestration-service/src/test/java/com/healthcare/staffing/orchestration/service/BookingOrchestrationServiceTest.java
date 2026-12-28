package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingOrchestrationServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Mock
    private BookingServiceClient bookingServiceClient;

    @Mock
    private CarerServiceClient carerServiceClient;

    private BookingOrchestrationService orchestrationService;

    @BeforeEach
    void setUp() {
        orchestrationService = new BookingOrchestrationService(bookingServiceClient, carerServiceClient);
    }

    private static SanitasPrincipal adminPrincipal() {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("synthetic-admin-sub")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal carerPrincipal(UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("synthetic-carer-sub")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    @Test
    void assignAndRemoveRejectCarerActingForAnotherCarerBeforeDownstreamCalls() {
        UUID ownCarerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        SanitasPrincipal carer = carerPrincipal(ownCarerId);

        assertThrows(DomainForbiddenException.class,
                () -> orchestrationService.assignCarerToBooking(carer, bookingId, otherCarerId, "k1"));
        assertThrows(DomainForbiddenException.class,
                () -> orchestrationService.removeCarerFromBooking(carer, bookingId, otherCarerId, "Sick", "k2"));

        verifyNoInteractions(bookingServiceClient, carerServiceClient);
    }

    @Test
    void assignCarer_TokenFailsAfterPhase1AndRollbackAlsoFails_SurfacesUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "post-p1-token-fail-unknown";

        when(bookingServiceClient.getBooking(bookingId))
                .thenThrow(new ServiceTokenAcquisitionException("IdP unavailable", null));
        doThrow(new ServiceTokenAcquisitionException("IdP still unavailable", null))
                .when(bookingServiceClient)
                .reconcilePulloutCarer(eq(bookingId), eq(carerId), anyString(),
                        eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, clientKey));

        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
        verify(carerServiceClient).verifyCarerAccess(carerId);
        verify(bookingServiceClient).bookCarer(bookingId, carerId, clientKey + ":book");
        verify(bookingServiceClient).reconcilePulloutCarer(
                eq(bookingId), eq(carerId), anyString(),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
        verifyNoMoreInteractions(carerServiceClient);
    }

    @Test
    void assignCarer_PreflightCarerAccessRejected_AbortsBeforeBooking() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        doThrow(new CarerServiceClient.CarerClientException("Cross-org carer forbidden", 403, null))
                .when(carerServiceClient)
                .verifyCarerAccess(carerId);

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, "preflight-403"));

        assertEquals(403, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(carerServiceClient).verifyCarerAccess(carerId);
        verifyNoInteractions(bookingServiceClient);
    }

    @Test
    void assignCarer_TokenFailsAtPhase2AndRecoversForRollback_PullsOutViaReconcilerAndReturns503() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "post-p1-token-fail-recovered";
        LocalDateTime start = LocalDateTime.of(2027, 6, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 6, 1, 16, 0);

        when(bookingServiceClient.getBooking(bookingId))
                .thenReturn(new BookingSummary(bookingId, start, end, "BOOKED", carerId));
        doThrow(new ServiceTokenAcquisitionException("Transient IdP error", null))
                .when(carerServiceClient)
                .blockAvailability(carerId, bookingId, start, end, clientKey + ":block");

        ServiceTokenAcquisitionException ex = assertThrows(
                ServiceTokenAcquisitionException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, clientKey));

        assertEquals(503, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(bookingServiceClient).reconcilePulloutCarer(
                eq(bookingId), eq(carerId), anyString(),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
    }

    @Test
    void removeCarer_TokenFailsAtPhase2AndRollbackAlsoFails_SurfacesUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "remove-p2-token-fail-unknown";

        doThrow(new ServiceTokenAcquisitionException("IdP unavailable", null))
                .when(carerServiceClient)
                .unblockAvailability(carerId, bookingId, clientKey + ":unblock");
        doThrow(new ServiceTokenAcquisitionException("IdP still unavailable", null))
                .when(bookingServiceClient)
                .reconcileBookCarer(bookingId, carerId, clientKey + ":rollback-book");

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.removeCarerFromBooking(
                        adminPrincipal(), bookingId, carerId, "Shift cancelled", clientKey));

        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
        verify(bookingServiceClient).pulloutCarer(
                bookingId, carerId, "Shift cancelled", clientKey + ":pullout", null);
        verify(bookingServiceClient).reconcileBookCarer(bookingId, carerId, clientKey + ":rollback-book");
    }

    @Test
    void removeCarer_TokenFailsAtPhase2AndRecoversForRollback_RebooksViaReconcilerAndReturns503() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "remove-p2-token-fail-recovered";

        doThrow(new ServiceTokenAcquisitionException("Transient IdP error", null))
                .when(carerServiceClient)
                .unblockAvailability(carerId, bookingId, clientKey + ":unblock");

        ServiceTokenAcquisitionException ex = assertThrows(
                ServiceTokenAcquisitionException.class,
                () -> orchestrationService.removeCarerFromBooking(
                        adminPrincipal(), bookingId, carerId, "Shift cancelled", clientKey));

        assertEquals(503, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(bookingServiceClient).reconcileBookCarer(bookingId, carerId, clientKey + ":rollback-book");
    }
}
