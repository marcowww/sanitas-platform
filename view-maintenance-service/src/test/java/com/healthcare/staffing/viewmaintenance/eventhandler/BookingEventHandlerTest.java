package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.BookingInvited;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class BookingEventHandlerTest {
    @Test
    void marksAvailableShiftAsInvitedWhenInvitationEventArrives() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var carer = new EligibleCarerDto();
        carer.setCarerId(carerId);
        var shift = new EligibleShiftDto();
        shift.setBookingId(bookingId);
        shift.setStatus("OPEN");
        var service = mock(ViewProjectionService.class);
        when(service.getEligibleCarersForShift(bookingId)).thenReturn(List.of(carer));
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(shift));
        var event = new BookingInvited(bookingId, carerId, "provider-demo");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals("INVITED", shift.getStatus());
        verify(service).updateAvailableShiftsForCarer(carerId, List.of(shift));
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
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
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
}
