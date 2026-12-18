package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingOrchestrationServiceTest {

    @Mock
    private BookingServiceClient bookingServiceClient;

    @Mock
    private CarerServiceClient carerServiceClient;

    private BookingOrchestrationService orchestrationService;

    @BeforeEach
    void setUp() {
        orchestrationService = new BookingOrchestrationService(bookingServiceClient, carerServiceClient);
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
                .pulloutCarer(eq(bookingId), eq(carerId), anyString(), eq("SYSTEM"),
                        eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.assignCarerToBooking(bookingId, carerId, "synthetic-admin", clientKey));

        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
        verify(bookingServiceClient).bookCarer(bookingId, carerId, "synthetic-admin", clientKey + ":book");
        verify(bookingServiceClient).pulloutCarer(
                eq(bookingId), eq(carerId), anyString(), eq("SYSTEM"),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
        verifyNoInteractions(carerServiceClient);
    }

    @Test
    void assignCarer_TokenFailsAtPhase2AndRecoversForRollback_PullsOutAndReturns503WithoutUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "post-p1-token-fail-recovered";
        LocalDateTime start = LocalDateTime.of(2027, 6, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 6, 1, 16, 0);

        when(bookingServiceClient.getBooking(bookingId))
                .thenReturn(new BookingSummary(bookingId, start, end, "BOOKED", carerId));
        doThrow(new ServiceTokenAcquisitionException("Transient IdP error", null))
                .when(carerServiceClient)
                .blockAvailability(carerId, bookingId, start, end, "synthetic-admin", clientKey + ":block");

        ServiceTokenAcquisitionException ex = assertThrows(
                ServiceTokenAcquisitionException.class,
                () -> orchestrationService.assignCarerToBooking(bookingId, carerId, "synthetic-admin", clientKey));

        assertEquals(503, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(bookingServiceClient).pulloutCarer(
                eq(bookingId), eq(carerId), anyString(), eq("SYSTEM"),
                eq(clientKey + ":rollback-pullout"), eq(clientKey + ":book"));
    }

    @Test
    void removeCarer_TokenFailsAtPhase2AndRollbackAlsoFails_SurfacesUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "remove-p2-token-fail-unknown";

        doThrow(new ServiceTokenAcquisitionException("IdP unavailable", null))
                .when(carerServiceClient)
                .unblockAvailability(carerId, bookingId, "synthetic-admin", clientKey + ":unblock");
        doThrow(new ServiceTokenAcquisitionException("IdP still unavailable", null))
                .when(bookingServiceClient)
                .bookCarer(bookingId, carerId, "synthetic-admin", clientKey + ":rollback-book");

        BookingOrchestrationService.OrchestrationException ex = assertThrows(
                BookingOrchestrationService.OrchestrationException.class,
                () -> orchestrationService.removeCarerFromBooking(
                        bookingId, carerId, "Shift cancelled", "synthetic-admin", clientKey));

        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
        verify(bookingServiceClient).pulloutCarer(
                bookingId, carerId, "Shift cancelled", "synthetic-admin", clientKey + ":pullout", null);
        verify(bookingServiceClient).bookCarer(bookingId, carerId, "synthetic-admin", clientKey + ":rollback-book");
    }

    @Test
    void removeCarer_TokenFailsAtPhase2AndRecoversForRollback_RebooksAndReturns503WithoutUnknownOutcome() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        String clientKey = "remove-p2-token-fail-recovered";

        doThrow(new ServiceTokenAcquisitionException("Transient IdP error", null))
                .when(carerServiceClient)
                .unblockAvailability(carerId, bookingId, "synthetic-admin", clientKey + ":unblock");

        ServiceTokenAcquisitionException ex = assertThrows(
                ServiceTokenAcquisitionException.class,
                () -> orchestrationService.removeCarerFromBooking(
                        bookingId, carerId, "Shift cancelled", "synthetic-admin", clientKey));

        assertEquals(503, ex.getStatusCode());
        assertFalse(ex.isUnknownOutcome());
        verify(bookingServiceClient).bookCarer(bookingId, carerId, "synthetic-admin", clientKey + ":rollback-book");
    }
}
