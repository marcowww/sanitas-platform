package com.healthcare.staffing.invitation.eventhandler;

import com.healthcare.staffing.invitation.service.InvitationService;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class BookingEventConsumerTest {

    @Mock
    private InvitationService invitationService;

    private BookingEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new BookingEventConsumer(invitationService);
    }

    @Test
    void dispatchesBookedCancelledAndModifiedEventsWithCorrelationMdcCleanup() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        BookingBooked booked = new BookingBooked(bookingId, carerId, 1L, "actor-1");
        ConsumerRecord<String, Object> record = new ConsumerRecord<>("booking-events", 0, 0L, bookingId.toString(), booked);
        record.headers().add(CorrelationIds.HEADER_NAME, "corr-kafka-inv-1".getBytes(StandardCharsets.UTF_8));

        doAnswer(inv -> {
            assertEquals("corr-kafka-inv-1", MDC.get(CorrelationIds.MDC_KEY));
            return 1;
        }).when(invitationService).supersedePendingInvitationsForBookedShift(
                bookingId, carerId, booked.getOccurredAt());

        consumer.handleBookingEvent(record);

        verify(invitationService).supersedePendingInvitationsForBookedShift(
                bookingId, carerId, booked.getOccurredAt());
        assertNull(MDC.get(CorrelationIds.MDC_KEY));

        BookingCancelled cancelled = new BookingCancelled(bookingId, "Ward closed", carerId, 2L, "actor-2");
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 1L, bookingId.toString(), cancelled));
        verify(invitationService).withdrawPendingInvitationsForCancelledBooking(bookingId, cancelled.getOccurredAt());

        BookingChanges changes = new BookingChanges();
        changes.setLocation("Manchester");
        BookingModified modified = new BookingModified(bookingId, changes, "Moved", 3L, "actor-3");
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 2L, bookingId.toString(), modified));
        verify(invitationService).withdrawPendingInvitationsForMaterialModification(
                bookingId, changes, modified.getOccurredAt());
    }

    @Test
    void ignoresNonActionableBookingEventsAndFailsClosedOnUnsupportedSchemaVersion() {
        UUID bookingId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        BookingCreated created = new BookingCreated(
                bookingId, orgId, facilityId, "DAY",
                Instant.parse("2027-05-03T08:00:00Z"), Instant.parse("2027-05-03T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, null, null, List.of("BLS"), 0L, "fm-1");
        BookingPullout pullout = new BookingPullout(bookingId, UUID.randomUUID(), "Sick", 2L, "carer-1");
        BookingCompleted completed = new BookingCompleted(bookingId, UUID.randomUUID(), 3L, "fm-1");
        BookingOpenToCarersChanged openChanged = new BookingOpenToCarersChanged(bookingId, false, 4L, "SYSTEM:booking-service");

        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0L, bookingId.toString(), created));
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 1L, bookingId.toString(), pullout));
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 2L, bookingId.toString(), completed));
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 3L, bookingId.toString(), openChanged));
        consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 4L, bookingId.toString(), "unexpected"));
        verifyNoInteractions(invitationService);

        BookingBooked futureVersion = new BookingBooked(bookingId, UUID.randomUUID(), 4L, "actor");
        futureVersion.setSchemaVersion(99);
        assertThrows(IllegalArgumentException.class, () ->
                consumer.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 4L, bookingId.toString(), futureVersion)));
        assertNull(MDC.get(CorrelationIds.MDC_KEY));
    }
}
