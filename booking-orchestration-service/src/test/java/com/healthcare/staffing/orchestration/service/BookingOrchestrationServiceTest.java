package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.dto.CarerSummary;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingOrchestrationServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final Instant START = Instant.parse("2027-06-01T08:00:00Z");
    private static final Instant END = Instant.parse("2027-06-01T16:00:00Z");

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

    private static CarerSummary eligibleCarer(UUID carerId) {
        return new CarerSummary(
                carerId, ORG_A, "RN", List.of("BLS", "ACLS"),
                "London", 51.5074, -0.1278, "CITIZEN", 30, "ACTIVE");
    }

    private static BookingSummary bookingSummary(UUID bookingId, String status, UUID assignedCarerId) {
        return new BookingSummary(
                bookingId, ORG_A, FAC_1, START, END, "RN", new BigDecimal("35.00"),
                "London", 51.5150, -0.1410, List.of("BLS"), status, assignedCarerId);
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
    void assignCarer_PreflightHardEligibilityFailuresRejectBeforeBooking() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // 1. Grade mismatch -> 409 CARER_NOT_ELIGIBLE before POST /book
        CarerSummary hcaCarer = new CarerSummary(
                carerId, ORG_A, "HCA", List.of("BLS"),
                "London", 51.5074, -0.1278, "CITIZEN", 30, "ACTIVE");
        when(carerServiceClient.getCarer(carerId)).thenReturn(hcaCarer);
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(bookingSummary(bookingId, "OPEN", null));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());

        DomainConflictException gradeEx = assertThrows(DomainConflictException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, "k-grade"));
        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE, gradeEx.getReasonCode());
        verify(bookingServiceClient, never()).bookCarer(any(), any(), any());

        // 2. Overlapping committed availability block -> 409 CARER_UNAVAILABLE_OVERLAP before POST /book
        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of(
                new AvailabilityBlockSummary(UUID.randomUUID(), carerId, UUID.randomUUID(),
                        Instant.parse("2027-06-01T14:00:00Z"), Instant.parse("2027-06-01T22:00:00Z"))));

        DomainConflictException overlapEx = assertThrows(DomainConflictException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, "k-overlap"));
        assertEquals(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP, overlapEx.getReasonCode());
        verify(bookingServiceClient, never()).bookCarer(any(), any(), any());

        // 3. Non-OPEN booking (booked by another carer) -> 409 SHIFT_NOT_OPEN before POST /book
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(bookingSummary(bookingId, "BOOKED", UUID.randomUUID()));

        DomainConflictException notOpenEx = assertThrows(DomainConflictException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, "k-booked"));
        assertEquals(ConflictReasonCodes.SHIFT_NOT_OPEN, notOpenEx.getReasonCode());
        verify(bookingServiceClient, never()).bookCarer(any(), any(), any());
    }

    @Test
    void assignCarer_PostBookEligibilityRaceRollsBackViaReconciler() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "race-grade-changed";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        BookingSummary openShift = bookingSummary(bookingId, "OPEN", null);
        BookingSummary editedLockedShift = new BookingSummary(
                bookingId, ORG_A, FAC_1, START, END, "ICU_SPECIALIST", new BigDecimal("45.00"),
                "London", 51.5150, -0.1410, List.of("BLS"), "BOOKED", carerId);
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(openShift, editedLockedShift);

        DomainConflictException ex = assertThrows(DomainConflictException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, clientKey));

        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE, ex.getReasonCode());
        verify(bookingServiceClient).bookCarer(bookingId, carerId, clientKey + ":book");
        verify(bookingServiceClient).reconcilePulloutCarer(
                eq(bookingId), eq(carerId), anyString(),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
        verify(carerServiceClient, never()).blockAvailability(any(), any(), any(), any(), any());
    }

    @Test
    void assignCarer_TokenFailsAfterPhase1AndRollbackAlsoFails_SurfacesUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "post-p1-token-fail-unknown";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(bookingServiceClient.getBooking(bookingId))
                .thenReturn(bookingSummary(bookingId, "OPEN", null))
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
        verify(carerServiceClient).getCarer(carerId);
        verify(bookingServiceClient).bookCarer(bookingId, carerId, clientKey + ":book");
        verify(bookingServiceClient).reconcilePulloutCarer(
                eq(bookingId), eq(carerId), anyString(),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
        verify(carerServiceClient, never()).blockAvailability(any(), any(), any(), any(), any());
    }

    @Test
    void assignCarer_PreflightCarerAccessRejected_AbortsBeforeBooking() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        when(carerServiceClient.getCarer(carerId))
                .thenThrow(new CarerServiceClient.CarerClientException("Cross-org carer forbidden", 403, null));

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, "preflight-403"));

        assertEquals(403, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(carerServiceClient).getCarer(carerId);
        verifyNoInteractions(bookingServiceClient);
    }

    @Test
    void assignCarer_TokenFailsAtPhase2AndRecoversForRollback_PullsOutViaReconcilerAndReturns503() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "post-p1-token-fail-recovered";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(bookingServiceClient.getBooking(bookingId))
                .thenReturn(
                        bookingSummary(bookingId, "OPEN", null),
                        bookingSummary(bookingId, "BOOKED", carerId));
        doThrow(new ServiceTokenAcquisitionException("Transient IdP error", null))
                .when(carerServiceClient)
                .blockAvailability(carerId, bookingId, START, END, clientKey + ":block");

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

    @Test
    void cancelBooking_BookedReleasesAvailabilityBlockAndOpenSkipsCarerService() {
        UUID bookedId = UUID.randomUUID();
        UUID openId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        when(bookingServiceClient.getBooking(bookedId)).thenReturn(bookingSummary(bookedId, "BOOKED", carerId));
        UUID released = orchestrationService.cancelBooking(adminPrincipal(), bookedId, "Ward closed", "cancel-key-1");
        assertEquals(carerId, released);
        verify(bookingServiceClient).cancelBooking(bookedId, "Ward closed");
        verify(carerServiceClient).reconcileUnblockAvailability(carerId, bookedId, "cancel-key-1:cancel-unblock");

        when(bookingServiceClient.getBooking(openId)).thenReturn(bookingSummary(openId, "OPEN", null));
        UUID releasedOpen = orchestrationService.cancelBooking(adminPrincipal(), openId, "No longer needed", "cancel-key-2");
        assertNull(releasedOpen);
        verify(bookingServiceClient).cancelBooking(openId, "No longer needed");
        verifyNoMoreInteractions(carerServiceClient);
    }

    @Test
    void cancelBooking_PreservesTimesheetReasonCodeAndSurfacesUnknownWhenUnblockFails() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        when(bookingServiceClient.getBooking(bookingId)).thenReturn(bookingSummary(bookingId, "BOOKED", carerId));
        doThrow(new BookingServiceClient.BookingClientException(
                "Timesheet already submitted", 409, ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED, null))
                .when(bookingServiceClient).cancelBooking(bookingId, "Too late");

        BookingOrchestrationService.OrchestrationException conflictEx = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.cancelBooking(adminPrincipal(), bookingId, "Too late", "cancel-ts"));
        assertEquals(409, conflictEx.getStatusCode());
        assertEquals(ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED, conflictEx.getReasonCode());
        verifyNoInteractions(carerServiceClient);

        reset(bookingServiceClient);
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(bookingSummary(bookingId, "BOOKED", carerId));
        doThrow(new CarerServiceClient.RetryableCarerServiceException("Carer service down", 503, null))
                .when(carerServiceClient).reconcileUnblockAvailability(carerId, bookingId, "cancel-fail:cancel-unblock");

        BookingOrchestrationService.OrchestrationException unknownEx = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.cancelBooking(adminPrincipal(), bookingId, "Ward closed", "cancel-fail"));
        assertEquals(500, unknownEx.getStatusCode());
        assertTrue(unknownEx.isUnknownOutcome());
    }

    @Test
    void assignCarer_Phase1UncertainAndCleanupBlockedByTimesheet_SurfacesUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "p1-uncertain-ts-lock";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(bookingSummary(bookingId, "OPEN", null));
        doThrow(new BookingServiceClient.RetryableBookingServiceException("Timeout", 503, null))
                .when(bookingServiceClient).bookCarer(bookingId, carerId, clientKey + ":book");
        doThrow(new BookingServiceClient.BookingClientException(
                "Worked hours already submitted", 409, ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED, null))
                .when(bookingServiceClient)
                .reconcilePulloutCarer(eq(bookingId), eq(carerId), anyString(),
                        eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.assignCarerToBooking(adminPrincipal(), bookingId, carerId, clientKey));

        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
    }
}
