package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.BookingClientException;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.RetryableBookingServiceException;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient.CarerClientException;
import com.healthcare.staffing.orchestration.client.CarerServiceClient.RetryableCarerServiceException;
import com.healthcare.staffing.orchestration.client.ShiftRequestClient;
import com.healthcare.staffing.orchestration.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.dto.CarerSummary;
import com.healthcare.staffing.orchestration.dto.ShiftRequestTicketSummary;
import com.healthcare.staffing.orchestration.dto.ShiftRequestView;
import com.healthcare.staffing.orchestration.service.BookingOrchestrationService.OrchestrationException;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ShiftRequestOrchestrationServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final Instant NOW = Instant.parse("2027-06-01T08:00:00Z");
    private static final Instant START = NOW.plus(Duration.ofDays(3));
    private static final Instant END = START.plus(Duration.ofHours(8));
    private static final Instant DEADLINE = NOW.plus(Duration.ofHours(12));

    @Mock
    private ShiftRequestClient shiftRequestClient;

    @Mock
    private BookingServiceClient bookingServiceClient;

    @Mock
    private CarerServiceClient carerServiceClient;

    private ShiftRequestOrchestrationService service;

    @BeforeEach
    void setUp() {
        service = new ShiftRequestOrchestrationService(
                shiftRequestClient,
                bookingServiceClient,
                carerServiceClient,
                Clock.fixed(NOW, ZoneOffset.UTC),
                50,
                100);
    }

    private static SanitasPrincipal carerPrincipal(UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("carer-sub")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .build());
    }

    private static SanitasPrincipal managerPrincipal() {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("fm-sub")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(FAC_1.toString()))
                .build());
    }

    private static CarerSummary eligibleCarer(UUID carerId) {
        return new CarerSummary(
                carerId, ORG_A, "RN", List.of("BLS", "ACLS"),
                "London", 51.5074, -0.1278, "CITIZEN", 30, "ACTIVE");
    }

    private static CarerSummary ineligibleCarer(UUID carerId) {
        return new CarerSummary(
                carerId, ORG_A, "HCA", List.of("BLS"),
                "London", 51.5074, -0.1278, "CITIZEN", 30, "ACTIVE");
    }

    private static BookingSummary booking(UUID bookingId, String status) {
        return new BookingSummary(
                bookingId, ORG_A, FAC_1, START, END, "RN", new BigDecimal("35.00"),
                "London", 51.5150, -0.1410, List.of("BLS"), status, null, 2L);
    }

    private static ShiftRequestTicketSummary ticket(
            UUID id, UUID bookingId, UUID carerId, String way, String state, String timeState,
            int attempt, Instant releaseNotBefore, boolean blockMayStillArrive) {
        String token = attempt > 0 ? "shift-request:" + id + ":" + attempt : null;
        return new ShiftRequestTicketSummary(
                id, bookingId, carerId, way, state, timeState, attempt, token,
                DEADLINE, START, END, releaseNotBefore, blockMayStillArrive);
    }

    private static ShiftRequestView view(
            UUID id, UUID bookingId, UUID carerId, String way, String state, boolean beingReserved, int attempt) {
        return new ShiftRequestView(
                id, bookingId, ORG_A, FAC_1, carerId, way, state, NOW, DEADLINE, beingReserved,
                attempt, 2L, "DAY", START, END, "RN", new BigDecimal("35.00"), "London",
                null, null, null, null, null);
    }

    @Test
    void takeShiftHoldHappyPathChecksEligibilityCreatesBlocksWithTokenAndReserves() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        String token = "shift-request:" + requestId + ":1";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k1"))
                .thenReturn(ticket(requestId, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true));
        when(shiftRequestClient.reserveRequest(requestId, 1))
                .thenReturn(ticket(requestId, bookingId, carerId, "HOLD", "WAITING", "RESERVED", 1, null, false));
        ShiftRequestView expected = view(requestId, bookingId, carerId, "HOLD", "WAITING", false, 1);
        when(shiftRequestClient.getShiftRequest(requestId)).thenReturn(expected);

        ShiftRequestView result = service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k1");

        assertEquals(expected, result);
        verify(carerServiceClient).blockAvailability(
                carerId, bookingId, START, END, "sr-blk-" + requestId + "-1", token);
        verify(shiftRequestClient).reserveRequest(requestId, 1);
    }

    @Test
    void takeShiftApplyCreatesRequestWithoutBlockingTime() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k-apply"))
                .thenReturn(ticket(requestId, bookingId, carerId, "APPLY", "WAITING", "NONE", 0, null, false));
        ShiftRequestView expected = view(requestId, bookingId, carerId, "APPLY", "WAITING", false, 0);
        when(shiftRequestClient.getShiftRequest(requestId)).thenReturn(expected);

        ShiftRequestView result = service.takeShift(carerPrincipal(carerId), bookingId, null, 2L, "k-apply");

        assertEquals("APPLY", result.way());
        verify(carerServiceClient, never()).blockAvailability(any(), any(), any(), any(), any(), any());
        verify(shiftRequestClient, never()).reserveRequest(any(), anyInt());
    }

    @Test
    void takeShiftIgnoresUnreleasedBlockForSameBookingSoBookingServiceReturnsTryAgainShortly() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of(
                new AvailabilityBlockSummary(UUID.randomUUID(), carerId, bookingId, START, END)));
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, null))
                .thenThrow(new BookingClientException("Releasing", 409, ConflictReasonCodes.TRY_AGAIN_SHORTLY, null));

        OrchestrationException ex = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, null));

        assertEquals(409, ex.getStatusCode());
        assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, ex.getReasonCode());
    }

    @Test
    void takeShiftHoldClosesOnDefiniteOverlapOrIneligibilityButNotOnAmbiguousCarer409Or5xx() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID req1 = UUID.randomUUID();
        UUID req2 = UUID.randomUUID();
        UUID req3 = UUID.randomUUID();

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());

        // 1. Definite CARER_UNAVAILABLE_OVERLAP -> ends as NOT_AVAILABLE
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k-ov"))
                .thenReturn(ticket(req1, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true));
        doThrow(new CarerClientException("Overlap", 409, ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP, null))
                .when(carerServiceClient).blockAvailability(eq(carerId), eq(bookingId), any(), any(), eq("sr-blk-" + req1 + "-1"), any());

        OrchestrationException ov = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-ov"));
        assertEquals(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP, ov.getReasonCode());
        verify(shiftRequestClient).endRequest(req1, "NOT_AVAILABLE", 1, null);

        // 2. Definite CARER_NOT_ELIGIBLE (carer became inactive) -> ends as NOT_ELIGIBLE
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k-inelig"))
                .thenReturn(ticket(req2, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true));
        doThrow(new CarerClientException("Inactive", 409, ConflictReasonCodes.CARER_NOT_ELIGIBLE, null))
                .when(carerServiceClient).blockAvailability(eq(carerId), eq(bookingId), any(), any(), eq("sr-blk-" + req2 + "-1"), any());

        OrchestrationException inelig = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-inelig"));
        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE, inelig.getReasonCode());
        verify(shiftRequestClient).endRequest(req2, "NOT_ELIGIBLE", 1, null);

        // 3. Ambiguous 409 without reasonCode (carer-service lock timeout) -> does NOT close request and maps to 503 TRY_AGAIN_SHORTLY
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k-lock"))
                .thenReturn(ticket(req3, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true));
        doThrow(new CarerClientException("Carer row locked", 409, null, null))
                .when(carerServiceClient).blockAvailability(eq(carerId), eq(bookingId), any(), any(), eq("sr-blk-" + req3 + "-1"), any());

        OrchestrationException lockEx = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-lock"));
        assertEquals(503, lockEx.getStatusCode());
        assertFalse(lockEx.isUnknownOutcome());
        assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, lockEx.getReasonCode());
        verify(shiftRequestClient, never()).endRequest(eq(req3), any(), any(), any());

        // 4. Uncertain 500 timeout -> does NOT close request and surfaces outcome=UNKNOWN
        doThrow(new RetryableCarerServiceException("Timeout", 503, null))
                .when(carerServiceClient).blockAvailability(eq(carerId), eq(bookingId), any(), any(), eq("sr-blk-" + req3 + "-1"), any());

        OrchestrationException unknownEx = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-lock"));
        assertEquals(500, unknownEx.getStatusCode());
        assertTrue(unknownEx.isUnknownOutcome());
        verify(shiftRequestClient, never()).endRequest(eq(req3), any(), any(), any());
    }

    @Test
    void takeShiftRejectsIneligibleCarerEvenWhenShiftStillShowsHeld() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        when(carerServiceClient.getCarer(carerId)).thenReturn(ineligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "HELD"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());

        DomainConflictException ex = assertThrows(DomainConflictException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-held"));
        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE, ex.getReasonCode());
        verify(shiftRequestClient, never()).createRequest(any(), any(), anyLong(), any());
    }

    @Test
    void takeShiftRejectsHigherTermsVersionButLetsBookingServiceDecideLowerVersion() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        // booking() has termsVersion = 2L
        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());

        // Caller requests termsVersion=3 > loaded booking termsVersion=2 -> SHIFT_TERMS_CHANGED before create
        DomainConflictException newer = assertThrows(DomainConflictException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 3L, "k-newer"));
        assertEquals(ConflictReasonCodes.SHIFT_TERMS_CHANGED, newer.getReasonCode());
        verify(shiftRequestClient, never()).createRequest(any(), any(), anyLong(), any());

        // Caller requests termsVersion=1 < loaded booking termsVersion=2 -> booking-service decides (e.g. waiting request after pay rise)
        ShiftRequestTicketSummary applyTicket = ticket(reqId, bookingId, carerId, "APPLY", "WAITING", "NONE", 0, null, false);
        when(shiftRequestClient.createRequest(bookingId, carerId, 1L, "k-older")).thenReturn(applyTicket);
        when(shiftRequestClient.getShiftRequest(reqId)).thenReturn(view(reqId, bookingId, carerId, "APPLY", "WAITING", false, 0));

        ShiftRequestView result = service.takeShift(carerPrincipal(carerId), bookingId, carerId, 1L, "k-older");
        assertEquals("WAITING", result.state());
        verify(shiftRequestClient).createRequest(bookingId, carerId, 1L, "k-older");
    }

    @Test
    void takeShiftHoldChecksStateBeforeReleasingBlockOnReserveRefusalAndKeepsBlockWhenAcceptedOrUnreadable() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        String token = "shift-request:" + reqId + ":1";

        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBookingAsReconciler(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(shiftRequestClient.createRequest(bookingId, carerId, 2L, "k-res"))
                .thenReturn(ticket(reqId, bookingId, carerId, "HOLD", "WAITING", "RESERVING", 1, null, true));
        when(shiftRequestClient.reserveRequest(reqId, 1))
                .thenThrow(new BookingClientException("Not waiting", 409, ConflictReasonCodes.REQUEST_NOT_WAITING, null));

        // 1. Late reserve refused while manager already ACCEPTED -> keep block, return ACCEPTED view!
        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "HOLD", "ACCEPTED", false, 1));
        ShiftRequestView accepted = service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-res");
        assertEquals("ACCEPTED", accepted.state());
        verify(carerServiceClient, never()).reconcileUnblockAvailability(any(), any(), any(), any());

        // 2. Late reserve refused while already WAITING with time RESERVED -> keep block, return WAITING view!
        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "HOLD", "WAITING", false, 1));
        ShiftRequestView waiting = service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-res");
        assertEquals("WAITING", waiting.state());
        verify(carerServiceClient, never()).reconcileUnblockAvailability(any(), any(), any(), any());

        // 3. Reserve refused and state lookup fails -> do NOT remove block (repair job cleans up ended requests)
        when(shiftRequestClient.getShiftRequest(reqId))
                .thenThrow(new RetryableBookingServiceException("Read down", 503, null, null));
        OrchestrationException unreadable = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-res"));
        assertEquals(ConflictReasonCodes.REQUEST_NOT_WAITING, unreadable.getReasonCode());
        verify(carerServiceClient, never()).reconcileUnblockAvailability(any(), any(), any(), any());

        // 4. Reserve refused and state confirms EXPIRED -> removes own block by token
        doReturn(view(reqId, bookingId, carerId, "HOLD", "EXPIRED", false, 1))
                .when(shiftRequestClient).getShiftRequest(reqId);
        OrchestrationException refused = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-res"));
        assertEquals(ConflictReasonCodes.REQUEST_NOT_WAITING, refused.getReasonCode());
        verify(carerServiceClient).reconcileUnblockAvailability(
                carerId, bookingId, "sr-unblk-" + reqId + "-1", token);

        // 5. Reserve returns 503 TRY_AGAIN_SHORTLY -> does NOT remove block and passes 503 TRY_AGAIN_SHORTLY through
        reset(carerServiceClient);
        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerServiceClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        doThrow(new RetryableBookingServiceException("Busy", 503, ConflictReasonCodes.TRY_AGAIN_SHORTLY, null))
                .when(shiftRequestClient).reserveRequest(reqId, 1);
        OrchestrationException busy = assertThrows(OrchestrationException.class,
                () -> service.takeShift(carerPrincipal(carerId), bookingId, carerId, 2L, "k-res"));
        assertEquals(503, busy.getStatusCode());
        assertFalse(busy.isUnknownOutcome());
        assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, busy.getReasonCode());
        verify(carerServiceClient, never()).reconcileUnblockAvailability(any(), any(), any(), any());
    }

    @Test
    void withdrawAndDeclineReleaseTimeImmediatelyAndSucceedEvenIfReleaseFails() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID req1 = UUID.randomUUID();
        UUID req2 = UUID.randomUUID();

        // 1. Withdraw of RESERVED hold (blockMayStillArrive=false) releases block & marks RELEASED immediately
        when(shiftRequestClient.endRequest(req1, "WITHDRAWN", null, null))
                .thenReturn(ticket(req1, bookingId, carerId, "HOLD", "WITHDRAWN", "RELEASING", 1, NOW.plusSeconds(10), false));
        when(shiftRequestClient.getShiftRequest(req1))
                .thenReturn(view(req1, bookingId, carerId, "HOLD", "WITHDRAWN", false, 1));

        ShiftRequestView withdrawn = service.withdrawShiftRequest(carerPrincipal(carerId), req1);
        assertEquals("WITHDRAWN", withdrawn.state());
        verify(carerServiceClient).unblockAvailability(carerId, bookingId, "sr-unblk-" + req1 + "-1", "shift-request:" + req1 + ":1");
        verify(shiftRequestClient).markReleased(req1, 1);

        // 2. Decline where unblock fails still returns DECLINED (repair job will retry release)
        when(shiftRequestClient.endRequest(req2, "DECLINED", null, "Different ward experience needed"))
                .thenReturn(ticket(req2, bookingId, carerId, "HOLD", "DECLINED", "RELEASING", 1, NOW.plusSeconds(10), false));
        doThrow(new RetryableCarerServiceException("Carer service down", 503, null))
                .when(carerServiceClient).unblockAvailability(eq(carerId), eq(bookingId), any(), any());
        when(shiftRequestClient.getShiftRequest(req2))
                .thenReturn(view(req2, bookingId, carerId, "HOLD", "DECLINED", false, 1));

        ShiftRequestView declined = service.declineShiftRequest(
                managerPrincipal(), req2, "  Different ward experience needed  ");
        assertEquals("DECLINED", declined.state());
        verify(shiftRequestClient, never()).markReleased(req2, 1);
    }

    @Test
    void acceptHoldClosesAsNotEligibleAndReleasesTimeOnlyOnDefiniteIneligibility() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();

        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "HOLD", "WAITING", false, 1));

        // 1. Unreachable carer-service does NOT close the request
        when(carerServiceClient.getCarer(carerId))
                .thenThrow(new RetryableCarerServiceException("Down", 503, null));
        OrchestrationException outage = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(503, outage.getStatusCode());
        verify(shiftRequestClient, never()).endRequest(any(), any(), any(), any());

        // 2. Definite ineligibility closes as NOT_ELIGIBLE and releases reserved block
        doReturn(ineligibleCarer(carerId)).when(carerServiceClient).getCarer(carerId);
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(booking(bookingId, "HELD"));
        when(shiftRequestClient.endRequest(reqId, "NOT_ELIGIBLE", 1, null))
                .thenReturn(ticket(reqId, bookingId, carerId, "HOLD", "CLOSED", "RELEASING", 1, NOW.plusSeconds(10), false));

        DomainConflictException ex = assertThrows(DomainConflictException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE, ex.getReasonCode());
        verify(shiftRequestClient).endRequest(reqId, "NOT_ELIGIBLE", 1, null);
        verify(carerServiceClient).unblockAvailability(carerId, bookingId, "sr-unblk-" + reqId + "-1", "shift-request:" + reqId + ":1");
        verify(shiftRequestClient).markReleased(reqId, 1);
        verify(shiftRequestClient, never()).confirmRequest(any(), anyInt());
    }

    @Test
    void acceptHoldSurfacesEndFailureHonestlyInsteadOfClaimingClosed() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();

        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "HOLD", "WAITING", false, 1));
        when(carerServiceClient.getCarer(carerId)).thenReturn(ineligibleCarer(carerId));
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(booking(bookingId, "HELD"));

        // 1. /end fails with generic 503 -> 500 outcome=UNKNOWN, no unblock
        when(shiftRequestClient.endRequest(reqId, "NOT_ELIGIBLE", 1, null))
                .thenThrow(new RetryableBookingServiceException("Down", 503, null, null));
        OrchestrationException unknown = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(500, unknown.getStatusCode());
        assertTrue(unknown.isUnknownOutcome());
        verify(carerServiceClient, never()).unblockAvailability(any(), any(), any(), any());

        // 2. /end fails with 503 TRY_AGAIN_SHORTLY -> passes 503 TRY_AGAIN_SHORTLY through
        doThrow(new RetryableBookingServiceException("Busy", 503, ConflictReasonCodes.TRY_AGAIN_SHORTLY, null))
                .when(shiftRequestClient).endRequest(reqId, "NOT_ELIGIBLE", 1, null);
        OrchestrationException busy = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(503, busy.getStatusCode());
        assertFalse(busy.isUnknownOutcome());
        assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, busy.getReasonCode());

        // 3. /end fails with 409 REQUEST_NOT_WAITING -> passes 409 through instead of CARER_NOT_ELIGIBLE
        doThrow(new BookingClientException("Not waiting", 409, ConflictReasonCodes.REQUEST_NOT_WAITING, null))
                .when(shiftRequestClient).endRequest(reqId, "NOT_ELIGIBLE", 1, null);
        OrchestrationException conflict = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(409, conflict.getStatusCode());
        assertEquals(ConflictReasonCodes.REQUEST_NOT_WAITING, conflict.getReasonCode());
        verify(carerServiceClient, never()).unblockAvailability(any(), any(), any(), any());
    }

    @Test
    void acceptApplyDoesNotChooseWhenCarerOrBookingServiceIsUnreachableAndSurfacesEndFailureHonestly() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();

        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "APPLY", "WAITING", false, 0));

        // 1. carer-service unreachable -> fails before chooseRequest is ever called
        when(carerServiceClient.getCarer(carerId))
                .thenThrow(new RetryableCarerServiceException("Carer service down", 503, null));
        OrchestrationException carerDown = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(503, carerDown.getStatusCode());
        verify(shiftRequestClient, never()).chooseRequest(any());

        // 2. booking-service getBooking unreachable -> fails before chooseRequest is ever called
        doReturn(eligibleCarer(carerId)).when(carerServiceClient).getCarer(carerId);
        when(bookingServiceClient.getBooking(bookingId))
                .thenThrow(new RetryableBookingServiceException("Booking read down", 503, null, null));
        OrchestrationException bookingDown = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(503, bookingDown.getStatusCode());
        verify(shiftRequestClient, never()).chooseRequest(any());

        // 3. Ineligible applicant: choose happens first, then /end failure (503 or 409) is surfaced honestly
        doReturn(ineligibleCarer(carerId)).when(carerServiceClient).getCarer(carerId);
        doReturn(booking(bookingId, "OPEN")).when(bookingServiceClient).getBooking(bookingId);
        when(shiftRequestClient.chooseRequest(reqId))
                .thenReturn(ticket(reqId, bookingId, carerId, "APPLY", "CHOSEN", "RESERVING", 1, null, true));
        when(shiftRequestClient.endRequest(reqId, "NOT_ELIGIBLE", 1, null))
                .thenThrow(new RetryableBookingServiceException("End down", 503, null, null));

        OrchestrationException endDown = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(500, endDown.getStatusCode());
        assertTrue(endDown.isUnknownOutcome());

        doThrow(new BookingClientException("Already ended", 409, ConflictReasonCodes.REQUEST_NOT_WAITING, null))
                .when(shiftRequestClient).endRequest(reqId, "NOT_ELIGIBLE", 1, null);
        OrchestrationException endConflict = assertThrows(OrchestrationException.class,
                () -> service.acceptShiftRequest(managerPrincipal(), reqId));
        assertEquals(409, endConflict.getStatusCode());
        assertEquals(ConflictReasonCodes.REQUEST_NOT_WAITING, endConflict.getReasonCode());
    }

    @Test
    void acceptApplyChoosesChecksEligibilityBlocksWithTokenAndConfirmsOrCleansUp() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        String token = "shift-request:" + reqId + ":1";

        when(shiftRequestClient.getShiftRequest(reqId))
                .thenReturn(view(reqId, bookingId, carerId, "APPLY", "WAITING", false, 0))
                .thenReturn(view(reqId, bookingId, carerId, "APPLY", "ACCEPTED", false, 1));
        when(shiftRequestClient.chooseRequest(reqId))
                .thenReturn(ticket(reqId, bookingId, carerId, "APPLY", "CHOSEN", "RESERVING", 1, null, true));
        when(carerServiceClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(bookingServiceClient.getBooking(bookingId)).thenReturn(booking(bookingId, "OPEN"));
        when(shiftRequestClient.confirmRequest(reqId, 1))
                .thenReturn(ticket(reqId, bookingId, carerId, "APPLY", "ACCEPTED", "RESERVED", 1, null, false));

        ShiftRequestView accepted = service.acceptShiftRequest(managerPrincipal(), reqId);
        assertEquals("ACCEPTED", accepted.state());
        InOrder order = inOrder(carerServiceClient, bookingServiceClient, shiftRequestClient);
        order.verify(carerServiceClient).getCarer(carerId);
        order.verify(bookingServiceClient).getBooking(bookingId);
        order.verify(shiftRequestClient).chooseRequest(reqId);
        order.verify(carerServiceClient).blockAvailability(
                carerId, bookingId, START, END, "sr-blk-" + reqId + "-1", token);
        order.verify(shiftRequestClient).confirmRequest(reqId, 1);

        // Fallback view omits termsVersion (null, not 0) when trailing read fails
        ShiftRequestView fallback = ShiftRequestView.fromTicketFallback(
                ticket(reqId, bookingId, carerId, "APPLY", "ACCEPTED", "RESERVED", 1, null, false));
        assertNull(fallback.termsVersion());
        assertEquals("ACCEPTED", fallback.state());
    }

    @Test
    void repairCycleRepairsBeforeUnblockingIgnores404AndStopsEarlyWhenDependencyUnreachable() {
        UUID booking1 = UUID.randomUUID();
        UUID booking2 = UUID.randomUUID();
        UUID booking3 = UUID.randomUUID();
        UUID carer1 = UUID.randomUUID();
        UUID carer2 = UUID.randomUUID();
        UUID carer3 = UUID.randomUUID();
        UUID stuckReq = UUID.randomUUID();
        UUID releasingReq = UUID.randomUUID();
        UUID thirdReq = UUID.randomUUID();

        ShiftRequestTicketSummary stuck = ticket(
                stuckReq, booking1, carer1, "HOLD", "WAITING", "RESERVING", 1, null, true);
        ShiftRequestTicketSummary repaired = ticket(
                stuckReq, booking1, carer1, "HOLD", "CLOSED", "RELEASING", 1, NOW.minusSeconds(1), true);
        ShiftRequestTicketSummary readyRelease = ticket(
                releasingReq, booking2, carer2, "HOLD", "EXPIRED", "RELEASING", 1, NOW.minusSeconds(5), false);
        ShiftRequestTicketSummary skippedAfterOutage = ticket(
                thirdReq, booking3, carer3, "HOLD", "EXPIRED", "RELEASING", 1, NOW.minusSeconds(5), false);

        when(shiftRequestClient.getUnfinished(0, 100)).thenReturn(
                new PageResponse<>(List.of(stuck, readyRelease, skippedAfterOutage), 0, 100, 3, 1, true, true));
        when(shiftRequestClient.repairRequest(stuckReq, 1)).thenReturn(repaired);
        // 404 on unblock (block was never created) is treated as already absent -> still marks RELEASED
        doThrow(new CarerClientException("Not found", 404, null, null))
                .when(carerServiceClient)
                .reconcileUnblockAvailability(carer1, booking1, "sr-unblk-" + stuckReq + "-1", "shift-request:" + stuckReq + ":1");
        // Second ticket hits 503 outage -> cycle stops early without attempting thirdReq
        doThrow(new RetryableCarerServiceException("Carer service down", 503, null))
                .when(carerServiceClient)
                .reconcileUnblockAvailability(carer2, booking2, "sr-unblk-" + releasingReq + "-1", "shift-request:" + releasingReq + ":1");

        int processed = service.runRepairCycle();

        assertEquals(1, processed);
        InOrder order = inOrder(shiftRequestClient, carerServiceClient);
        order.verify(shiftRequestClient).repairRequest(stuckReq, 1);
        order.verify(carerServiceClient).reconcileUnblockAvailability(
                carer1, booking1, "sr-unblk-" + stuckReq + "-1", "shift-request:" + stuckReq + ":1");
        order.verify(shiftRequestClient).reconcileMarkReleased(stuckReq, 1);
        verify(carerServiceClient, never()).releaseBookingBlocks(any());
        verify(carerServiceClient, never()).reconcileUnblockAvailability(eq(carer3), any(), any(), any());
    }

    @Test
    void takeShiftRejectsSpoofedCarerIdAndNonCarerCallersBeforeDownstreamCalls() {
        UUID ownCarer = UUID.randomUUID();
        UUID otherCarer = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        assertThrows(DomainForbiddenException.class,
                () -> service.takeShift(carerPrincipal(ownCarer), bookingId, otherCarer, 0L, null));
        assertThrows(DomainForbiddenException.class,
                () -> service.takeShift(managerPrincipal(), bookingId, ownCarer, 0L, null));
        assertThrows(DomainForbiddenException.class,
                () -> service.acceptShiftRequest(carerPrincipal(ownCarer), UUID.randomUUID()));

        verifyNoInteractions(shiftRequestClient, bookingServiceClient, carerServiceClient);
    }
}
