package com.healthcare.staffing.viewmaintenance.eventhandler;

import tools.jackson.databind.json.JsonMapper;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class BookingEventHandlerTest {
    @Test
    void doesNotLogBookingEventData(CapturedOutput output) {
        UUID bookingId = UUID.randomUUID();
        var event = new com.healthcare.staffing.shared.events.booking.BookingCreated(
                bookingId, UUID.randomUUID(), "SHIFT_PRIVATE_MARKER",
                java.time.LocalDateTime.of(2026, 12, 10, 9, 0),
                java.time.LocalDateTime.of(2026, 12, 10, 17, 0),
                "GRADE_PRIVATE_MARKER", new BigDecimal("25"),
                "LOCATION_PRIVATE_MARKER", "REQUIREMENTS_PRIVATE_MARKER",
                List.of("QUALIFICATION_PRIVATE_MARKER"));
        var service = mock(ViewProjectionService.class);
        var record = new ConsumerRecord<String, Object>("booking-events", 0, 0, bookingId.toString(), event);
        record.headers().add("X-Correlation-Id", "corr-booking-evt-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        new BookingEventHandler(service, new EligibilityRulesEngine()).handleBookingEvent(record);

        org.junit.jupiter.api.Assertions.assertTrue(output.getOut().contains(event.getEventId()));
        assertFalse(output.getOut().contains(bookingId.toString()));
        assertFalse(output.getOut().contains("SHIFT_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("GRADE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LOCATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("REQUIREMENTS_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("QUALIFICATION_PRIVATE_MARKER"));
        org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("correlationId"));
    }

    @Test
    void updatesRateInStoredBookingAndExistingEligibleShiftAfterJsonRoundTrip() throws Exception {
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

        var original = new BookingModified(bookingId,
                Map.of("hourlyRate", Map.of("old", new BigDecimal("25"), "new", new BigDecimal("27.1234567890123456789"))), "test");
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
        var event = new BookingModified(bookingId, Map.of(
                "grade", Map.of("old", "RN", "new", "HCA"),
                "hourlyRate", Map.of("old", 25, "new", 27)), "test");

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
        var oldStart = java.time.LocalDateTime.of(2027, 5, 1, 8, 0);
        var oldEnd = java.time.LocalDateTime.of(2027, 5, 1, 16, 0);
        var newStart = java.time.LocalDateTime.of(2027, 5, 1, 9, 0);
        var newEnd = java.time.LocalDateTime.of(2027, 5, 1, 17, 0);

        var projection = new EligibilityRulesEngine.BookingProjection();
        projection.setBookingId(bookingId);
        projection.setStartTime(oldStart);
        projection.setEndTime(oldEnd);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getAllCarerIds()).thenReturn(Set.of());

        var original = new BookingModified(bookingId, Map.of(
                "startTime", Map.of("old", oldStart, "new", newStart),
                "endTime", Map.of("old", oldEnd, "new", newEnd)), "Shifted");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), BookingModified.class);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), roundTripped));

        assertEquals(newStart, projection.getStartTime());
        assertEquals(newEnd, projection.getEndTime());
        verify(service).storeBookingData(bookingId, projection);
    }

    static Stream<Arguments> invalidTimestampInputs() {
        return Stream.of(
                Arguments.of("startTime", ""),
                Arguments.of("startTime", "   "),
                Arguments.of("startTime", "not-a-timestamp"),
                Arguments.of("startTime", 12345),
                Arguments.of("startTime", null),
                Arguments.of("endTime", ""),
                Arguments.of("endTime", "   "),
                Arguments.of("endTime", "2027-99-99T00:00:00"),
                Arguments.of("endTime", 99999),
                Arguments.of("endTime", null)
        );
    }

    @ParameterizedTest
    @MethodSource("invalidTimestampInputs")
    void rejectsMalformedBlankNullAndNonStringTimeUpdatesWithoutMutatingProjections(String field, Object invalidValue) {
        UUID bookingId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection();
        projection.setBookingId(bookingId);
        projection.setStartTime(LocalDateTime.of(2027, 5, 1, 8, 0));
        projection.setEndTime(LocalDateTime.of(2027, 5, 1, 16, 0));

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);

        Map<String, Object> changeEntry = new HashMap<>();
        changeEntry.put("old", "2027-05-01T08:00:00");
        changeEntry.put("new", invalidValue);
        var event = new BookingModified(bookingId, Map.of(field, changeEntry), "Bad timestamp");

        assertThrows(IllegalArgumentException.class, () ->
                new BookingEventHandler(service, new EligibilityRulesEngine())
                        .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event)));
        verify(service, never()).removeBookingProjections(any());
        verify(service, never()).storeBookingData(any(), any());
    }

    @Test
    void timeUpdateExcludesCarersWithOverlappingBookedShiftButAllowsBackToBackShift() {
        UUID openBookingId = UUID.randomUUID();
        UUID bookedBookingId = UUID.randomUUID();
        UUID overlappingCarerId = UUID.randomUUID();
        UUID backToBackCarerId = UUID.randomUUID();

        UUID orgId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        var openBooking = new EligibilityRulesEngine.BookingProjection(
                openBookingId, orgId, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 5, 1, 8, 0),
                LocalDateTime.of(2027, 5, 1, 12, 0));

        var overlappingCarer = new EligibilityRulesEngine.CarerProjection(
                overlappingCarerId, orgId, "Overlap", "Nurse", "overlap@example.test", "000",
                "RN", List.of("BLS"), "London", "CITIZEN", 50);
        var backToBackCarer = new EligibilityRulesEngine.CarerProjection(
                backToBackCarerId, orgId, "BackToBack", "Nurse", "b2b@example.test", "000",
                "RN", List.of("BLS"), "London", "CITIZEN", 50);

        // Existing BOOKED shift 12:00-20:00 for overlappingCarer (overlaps moved 10:00-14:00)
        var overlappingBookedShift = new EligibleShiftDto(
                bookedBookingId, UUID.randomUUID(), null, "AFTERNOON",
                LocalDateTime.of(2027, 5, 1, 12, 0),
                LocalDateTime.of(2027, 5, 1, 20, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);

        // Existing BOOKED shift 14:00-22:00 for backToBackCarer (touches moved 10:00-14:00 at boundary)
        var backToBackBookedShift = new EligibleShiftDto(
                UUID.randomUUID(), UUID.randomUUID(), null, "LATE",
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

        var timeMove = new BookingModified(openBookingId, Map.of(
                "startTime", Map.of("old", "2027-05-01T08:00:00", "new", "2027-05-01T10:00:00"),
                "endTime", Map.of("old", "2027-05-01T12:00:00", "new", "2027-05-01T14:00:00")), "Moved shift");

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
        var original = new BookingCompleted(bookingId, carerId);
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
        UUID orgA = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID orgB = UUID.fromString("22222222-2222-2222-2222-222222222222");

        var booking = new EligibilityRulesEngine.BookingProjection(
                bookingId, orgA, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 5, 1, 8, 0),
                LocalDateTime.of(2027, 5, 1, 16, 0));
        var foreignCarer = new EligibilityRulesEngine.CarerProjection(
                carerId, orgB, "Foreign", "Nurse", "foreign@example.test", "000",
                "RN", List.of("BLS"), "London", "CITIZEN", 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(booking);
        when(service.getCarerData(carerId)).thenReturn(foreignCarer);

        var event = new BookingBooked(bookingId, carerId, "admin-sub-1");
        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        verify(service, never()).updateAvailableShiftsForCarer(any(), any());
        verify(service, never()).updateEligibleCarersForShift(any(), any());
    }
}
