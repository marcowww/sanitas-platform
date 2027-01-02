package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShiftRequestUpkeepTest {

    private final BookingRepository bookings = mock(BookingRepository.class);
    private final ShiftRequestRepository requests = mock(ShiftRequestRepository.class);
    private final ShiftGate gate = mock(ShiftGate.class);
    private final OpenMarkPublisher publisher = mock(OpenMarkPublisher.class);

    @Test
    void oneFailingStepDoesntStopTheOthers() {
        UUID wrongMark = UUID.randomUUID();
        UUID unsentMark = UUID.randomUUID();
        when(gate.now()).thenReturn(Instant.parse("2027-03-01T08:00:00Z"));
        when(requests.findBookingIdsWithOverdueRequests(any(), any())).thenThrow(new QueryTimeoutException("slow"));
        when(bookings.findIdsWithWrongOpenMark(any(), any())).thenReturn(List.of(wrongMark))
                .thenThrow(new QueryTimeoutException("slow"));
        when(bookings.findIdsWithUnsentOpenMark(any())).thenReturn(List.of())
                .thenReturn(List.of(unsentMark));
        ShiftRequestUpkeep upkeep = new ShiftRequestUpkeep(bookings, requests, gate, publisher);

        upkeep.run();
        verify(gate).settle(wrongMark);
        upkeep.run();
        verify(publisher).publish(unsentMark);
    }
}
