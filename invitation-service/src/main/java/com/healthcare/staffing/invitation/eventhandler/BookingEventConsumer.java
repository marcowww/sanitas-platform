package com.healthcare.staffing.invitation.eventhandler;

import com.healthcare.staffing.invitation.service.InvitationService;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingEvent;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes v1 {@code booking-events} to keep pending shift invitations consistent with booking
 * lifecycle transitions (PF-15 / #41):
 * <ul>
 *   <li>{@link BookingBooked}: supersedes competing {@code PENDING} invitations on that shift</li>
 *   <li>{@link BookingCancelled}: withdraws all {@code PENDING} invitations on that shift</li>
 *   <li>{@link BookingModified}: withdraws {@code PENDING} invitations when material terms change
 *       or {@code hourlyRate} drops below an invitation's {@code offeredHourlyRate}</li>
 * </ul>
 */
@Component
public class BookingEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(BookingEventConsumer.class);

    private final InvitationService invitationService;

    public BookingEventConsumer(InvitationService invitationService) {
        this.invitationService = invitationService;
    }

    @KafkaListener(topics = "booking-events", groupId = "${spring.kafka.consumer.group-id}")
    public void handleBookingEvent(ConsumerRecord<String, Object> record) {
        Header correlationHeader = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        String correlationId = CorrelationIds.normalizeOrGenerate(
                correlationHeader != null ? correlationHeader.value() : null);
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        try {
            Object event = record.value();
            if (!(event instanceof BookingEvent bookingEvent)) {
                log.warn("Ignoring unexpected booking-events payload type: {}",
                        event != null ? event.getClass().getSimpleName() : "null");
                return;
            }
            log.info("Received booking event type={} eventId={} schemaVersion={} aggregateVersion={}",
                    event.getClass().getSimpleName(),
                    bookingEvent.getEventId(),
                    bookingEvent.getSchemaVersion(),
                    bookingEvent.getAggregateVersion());
            if (bookingEvent.getSchemaVersion() != BookingEvent.CURRENT_SCHEMA_VERSION) {
                throw new IllegalArgumentException(
                        "Unsupported booking event schemaVersion: " + bookingEvent.getSchemaVersion());
            }
            if (bookingEvent.getBookingId() == null) {
                throw new IllegalArgumentException("Booking event is missing bookingId");
            }

            if (event instanceof BookingBooked booked) {
                invitationService.supersedePendingInvitationsForBookedShift(
                        booked.getBookingId(), booked.getCarerId(), booked.getOccurredAt());
            } else if (event instanceof BookingCancelled cancelled) {
                invitationService.withdrawPendingInvitationsForCancelledBooking(
                        cancelled.getBookingId(), cancelled.getOccurredAt());
            } else if (event instanceof BookingModified modified) {
                invitationService.withdrawPendingInvitationsForMaterialModification(
                        modified.getBookingId(), modified.getChanges(), modified.getOccurredAt());
            } else if (event instanceof BookingCreated
                    || event instanceof BookingPullout
                    || event instanceof BookingCompleted
                    || event instanceof BookingOpenToCarersChanged) {
                log.debug("No invitation lifecycle action required for {}", event.getClass().getSimpleName());
            } else {
                log.warn("Unhandled BookingEvent subtype: {}", event.getClass().getSimpleName());
            }
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }
}
