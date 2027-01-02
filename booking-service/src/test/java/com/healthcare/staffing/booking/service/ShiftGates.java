package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.InvitationLockRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import jakarta.persistence.EntityManager;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/** Shift gates for tests about shifts that have no requests or invitations. */
public final class ShiftGates {

    private ShiftGates() {
    }

    /** The locking query finds whatever the test's {@code findById} finds. */
    public static ShiftGate mocked(BookingRepository bookings, Clock clock) {
        lenient().when(bookings.findByIdForUpdate(any()))
                .thenAnswer(call -> bookings.findById(call.getArgument(0)));
        return new ShiftGate(bookings, mock(ShiftRequestRepository.class), mock(InvitationLockRepository.class),
                mock(OpenMarkPublisher.class), mock(EntityManager.class), clock);
    }

    @SuppressWarnings("unchecked")
    public static ShiftGate real(BookingRepository bookings, ShiftRequestRepository requests,
                                 InvitationLockRepository locks, EntityManager entityManager, Clock clock) {
        OpenMarkPublisher publisher = new OpenMarkPublisher(bookings, mock(KafkaTemplate.class), task -> { });
        return new ShiftGate(bookings, requests, locks, publisher, entityManager, clock);
    }
}
