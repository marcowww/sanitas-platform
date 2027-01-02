package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Ends requests nobody answered in time, reopens shifts whose invitations ran out, and sends open
 * marks that Kafka hasn't confirmed (#80). Every step checks again behind the shift's lock, so two
 * copies of the service can run it at the same time. It also runs while the feature is switched off,
 * because carers may still be waiting. A step that fails doesn't stop the others.
 */
@Component
public class ShiftRequestUpkeep {

    private static final Logger logger = LoggerFactory.getLogger(ShiftRequestUpkeep.class);
    private static final Limit BATCH = Limit.of(200);

    private final BookingRepository bookings;
    private final ShiftRequestRepository requests;
    private final ShiftGate gate;
    private final OpenMarkPublisher openMarkPublisher;

    public ShiftRequestUpkeep(BookingRepository bookings, ShiftRequestRepository requests,
                              ShiftGate gate, OpenMarkPublisher openMarkPublisher) {
        this.bookings = bookings;
        this.requests = requests;
        this.gate = gate;
        this.openMarkPublisher = openMarkPublisher;
    }

    @Scheduled(fixedDelayString = "${sanitas.shift-requests.upkeep-interval-ms:15000}")
    public void run() {
        Instant now = gate.now();
        step("end overdue requests", () -> settle(requests.findBookingIdsWithOverdueRequests(now, BATCH)));
        step("correct open marks", () -> settle(bookings.findIdsWithWrongOpenMark(now, BATCH)));
        step("send open marks", this::sendOpenMarks);
    }

    private void settle(List<UUID> bookingIds) {
        bookingIds.forEach(bookingId -> step("settle a shift", () -> gate.settle(bookingId)));
    }

    private void sendOpenMarks() {
        for (UUID bookingId : bookings.findIdsWithUnsentOpenMark(BATCH)) {
            if (!openMarkPublisher.publish(bookingId)) {
                return; // Kafka is unreachable: don't wait for a timeout on every shift
            }
        }
    }

    private static void step(String name, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            logger.warn("Could not {} ({}); trying again next time", name, e.getClass().getSimpleName());
        }
    }
}
