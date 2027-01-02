package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tells the lists of open shifts whether carers may see a shift. The mark stays "unsent" in the
 * database until Kafka confirms it, so a lost event is sent again by {@link ShiftRequestUpkeep}. The
 * event carries the current value and its version, so receiving it twice or late does no harm.
 */
@Component
public class OpenMarkPublisher {

    private static final Logger logger = LoggerFactory.getLogger(OpenMarkPublisher.class);
    private static final long CONFIRMATION_TIMEOUT_SECONDS = 10;

    private final BookingRepository bookings;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final Executor executor;

    public OpenMarkPublisher(BookingRepository bookings,
                             KafkaTemplate<String, Object> kafkaTemplate,
                             @Qualifier("openMarkExecutor") Executor executor) {
        this.bookings = bookings;
        this.kafkaTemplate = kafkaTemplate;
        this.executor = executor;
    }

    void publishAfterCommit(UUID bookingId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    executor.execute(() -> publish(bookingId));
                } catch (TaskRejectedException e) {
                    logger.info("Too busy to send an open mark now; the upkeep job will send it");
                }
            }
        });
    }

    /** Returns false when Kafka didn't confirm. The mark then stays unsent. */
    boolean publish(UUID bookingId) {
        try {
            BookingRepository.OpenMark mark = bookings.findUnsentOpenMark(bookingId).orElse(null);
            if (mark == null) {
                return true;
            }
            BookingOpenToCarersChanged event = new BookingOpenToCarersChanged(
                    bookingId, mark.openToCarers(), mark.version(), ShiftGate.SYSTEM_ACTOR);
            kafkaTemplate.send(BookingService.BOOKING_EVENTS_TOPIC, bookingId.toString(), event)
                    .get(CONFIRMATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            bookings.markOpenMarkSent(bookingId, mark.version());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            logger.warn("Could not send an open mark ({}); the upkeep job will try again",
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
