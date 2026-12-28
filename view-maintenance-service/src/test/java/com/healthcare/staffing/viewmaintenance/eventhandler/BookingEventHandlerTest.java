package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class BookingEventHandlerTest {
    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void doesNotLogBookingEventData(CapturedOutput output) {
        UUID bookingId = UUID.randomUUID();
        var event = new BookingCreated(
                bookingId, ORG_A, UUID.randomUUID(), "SHIFT_PRIVATE_MARKER",
                LocalDateTime.of(2026, 12, 10, 9, 0),
                LocalDateTime.of(2026, 12, 10, 17, 0),
                "GRADE_PRIVATE_MARKER", new BigDecimal("25"),
                "LOCATION_PRIVATE_MARKER", "REQUIREMENTS_PRIVATE_MARKER",
                List.of("QUALIFICATION_PRIVATE_MARKER"), 0L, "admin-sub-1");
        var service = mock(ViewProjectionService.class);
        var record = new ConsumerRecord<String, Object>("booking-events", 0, 0, bookingId.toString(), event);
        record.headers().add("X-Correlation-Id", "corr-booking-evt-1".getBytes(StandardCharsets.UTF_8));

        new BookingEventHandler(service, new EligibilityRulesEngine()).handleBookingEvent(record);

        assertTrue(output.getOut().contains(event.getEventId()));
        assertFalse(output.getOut().contains(bookingId.toString()));
        assertFalse(output.getOut().contains("SHIFT_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("GRADE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LOCATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("REQUIREMENTS_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("QUALIFICATION_PRIVATE_MARKER"));
        assertNull(org.slf4j.MDC.get("correlationId"));
    }

    @Test
    void updatesRateInStoredBookingAndExistingEligibleShiftAfterJsonRoundTrip() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection();
        projection.setBookingId(bookingId);
        projection.setHourlyRate(new BigDecimal("25"));
        var carer = new EligibleCarerDto();
        carer.setCarerId(carerId);
        var shift = new EligibleShiftDto();
        shift.setBookingId(bookingId);
        shift.setHourlyRate(new BigDecimal("25"));
        var otherShift = new EligibleShiftDto();
        otherShift.setBookingId(UUID.randomUUID());
        otherShift.setHourlyRate(new BigDecimal("30"));
        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getEligibleCarersForShift(bookingId)).thenReturn(List.of(carer));
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(shift, otherShift));

        BookingChanges changes = new BookingChanges();
        changes.setHourlyRate(new BigDecimal("27.1234567890123456789"));
        var original = new BookingModified(bookingId, changes, "test", 1L, "admin-sub-1");
        var mapper = JsonMapper.builder().build();
        var event = mapper.readValue(mapper.writeValueAsBytes(original), BookingModified.class);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals(new BigDecimal("27.1234567890123456789"), projection.getHourlyRate());
        assertEquals(new BigDecimal("27.1234567890123456789"), shift.getHourlyRate());
        assertEquals(new BigDecimal("30"), otherShift.getHourlyRate());
        verify(service).storeBookingData(bookingId, projection);
        verify(service).updateAvailableShiftsForCarer(carerId, List.of(shift, otherShift));
        verify(service, never()).removeBookingProjections(any());
    }

    @Test
    void storesBookingAfterRecalculationRemovesOldProjections() {
        UUID bookingId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection();
        projection.setBookingId(bookingId);
        projection.setGrade("RN");
        projection.setHourlyRate(new BigDecimal("25"));
        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getAllCarerIds()).thenReturn(Set.of());

        BookingChanges changes = new BookingChanges();
        changes.setGrade("HCA");
        changes.setHourlyRate(new BigDecimal("27"));
        var event = new BookingModified(bookingId, changes, "test", 1L, "admin-sub-1");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals(new BigDecimal("27"), projection.getHourlyRate());
        assertEquals("HCA", projection.getGrade());
        var order = inOrder(service);
        order.verify(service).removeBookingProjections(bookingId);
        order.verify(service).storeBookingData(bookingId, projection);
        order.verify(service).updateEligibleCarersForShift(bookingId, List.of());
    }

    @Test
    void updatesStartAndEndTimesAfterJsonRoundTrip() {
        UUID bookingId = UUID.randomUUID();
        var oldStart = LocalDateTime.of(2027, 5, 1, 8, 0);
        var oldEnd = LocalDateTime.of(2027, 5, 1, 16, 0);
        var newStart = LocalDateTime.of(2027, 5, 1, 9, 0);
        var newEnd = LocalDateTime.of(2027, 5, 1, 17, 0);

        var projection = new EligibilityRulesEngine.BookingProjection();
        projection.setBookingId(bookingId);
        projection.setStartTime(oldStart);
        projection.setEndTime(oldEnd);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getAllCarerIds()).thenReturn(Set.of());

        BookingChanges changes = new BookingChanges();
        changes.setStartTime(newStart);
        changes.setEndTime(newEnd);
        var original = new BookingModified(bookingId, changes, "Shifted", 1L, "admin-sub-1");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), BookingModified.class);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), roundTripped));

        assertEquals(newStart, projection.getStartTime());
        assertEquals(newEnd, projection.getEndTime());
        verify(service).storeBookingData(bookingId, projection);
    }

    @Test
    void rejectsUnsupportedSchemaVersionWithoutMutatingProjections() {
        UUID bookingId = UUID.randomUUID();
        var service = mock(ViewProjectionService.class);
        var futureEvent = new BookingCompleted(bookingId, UUID.randomUUID(), 1L, "admin-sub-1");
        futureEvent.setSchemaVersion(99);

        assertThrows(IllegalArgumentException.class, () ->
                new BookingEventHandler(service, new EligibilityRulesEngine())
                        .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), futureEvent)));
        verifyNoInteractions(service);
    }

    @Test
    void timeUpdateExcludesCarersWithOverlappingBookedShiftButAllowsBackToBackShift() {
        UUID openBookingId = UUID.randomUUID();
        UUID bookedBookingId = UUID.randomUUID();
        UUID overlappingCarerId = UUID.randomUUID();
        UUID backToBackCarerId = UUID.randomUUID();

        var openBooking = new EligibilityRulesEngine.BookingProjection(
                openBookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 5, 1, 8, 0),
                LocalDateTime.of(2027, 5, 1, 12, 0));

        var overlappingCarer = new EligibilityRulesEngine.CarerProjection(
                overlappingCarerId, ORG_A, "Overlap", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);
        var backToBackCarer = new EligibilityRulesEngine.CarerProjection(
                backToBackCarerId, ORG_A, "BackToBack", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var overlappingBookedShift = new EligibleShiftDto(
                bookedBookingId, ORG_A, UUID.randomUUID(), null, "AFTERNOON",
                LocalDateTime.of(2027, 5, 1, 12, 0),
                LocalDateTime.of(2027, 5, 1, 20, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);

        var backToBackBookedShift = new EligibleShiftDto(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), null, "LATE",
                LocalDateTime.of(2027, 5, 1, 14, 0),
                LocalDateTime.of(2027, 5, 1, 22, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(openBookingId)).thenReturn(openBooking);
        when(service.getAllCarerIds()).thenReturn(Set.of(overlappingCarerId.toString(), backToBackCarerId.toString()));
        when(service.getCarerData(overlappingCarerId)).thenReturn(overlappingCarer);
        when(service.getCarerData(backToBackCarerId)).thenReturn(backToBackCarer);
        when(service.getAvailableShiftsForCarer(overlappingCarerId)).thenReturn(List.of(overlappingBookedShift));
        when(service.getAvailableShiftsForCarer(backToBackCarerId)).thenReturn(List.of(backToBackBookedShift));

        BookingChanges changes = new BookingChanges();
        changes.setStartTime(LocalDateTime.of(2027, 5, 1, 10, 0));
        changes.setEndTime(LocalDateTime.of(2027, 5, 1, 14, 0));
        var timeMove = new BookingModified(openBookingId, changes, "Moved shift", 1L, "admin-sub-1");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, openBookingId.toString(), timeMove));

        @SuppressWarnings("unchecked")
        var eligibleCarersCaptor = org.mockito.ArgumentCaptor.forClass((Class<List<EligibleCarerDto>>) (Class<?>) List.class);
        verify(service).updateEligibleCarersForShift(eq(openBookingId), eligibleCarersCaptor.capture());
        List<EligibleCarerDto> eligibleCarers = eligibleCarersCaptor.getValue();
        assertEquals(1, eligibleCarers.size());
        assertEquals(backToBackCarerId, eligibleCarers.get(0).getCarerId());
        verify(service, never()).updateAvailableShiftsForCarer(eq(overlappingCarerId), any());
        verify(service).updateAvailableShiftsForCarer(eq(backToBackCarerId), any());
    }

    @Test
    void handlesBookingCompletedByRemovingBookingProjections() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var service = mock(ViewProjectionService.class);
        var original = new BookingCompleted(bookingId, carerId, 2L, "fm-sub-1");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), BookingCompleted.class);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), roundTripped));

        assertEquals(carerId, roundTripped.getAssignedCarerId());
        verify(service).removeBookingProjections(bookingId);
    }

    @Test
    void ignoresBookingBookedWhenBookingAndCarerBelongToDifferentOrganisations() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        var booking = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 5, 1, 8, 0),
                LocalDateTime.of(2027, 5, 1, 16, 0));
        var foreignCarer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_B, "Foreign", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(booking);
        when(service.getCarerData(carerId)).thenReturn(foreignCarer);

        var event = new BookingBooked(bookingId, carerId, 1L, "admin-sub-1");
        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        verify(service, never()).updateAvailableShiftsForCarer(any(), any());
        verify(service, never()).updateEligibleCarersForShift(any(), any());
    }
}
