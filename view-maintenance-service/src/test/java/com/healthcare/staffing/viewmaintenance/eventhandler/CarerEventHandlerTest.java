package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.CarerUpdated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class CarerEventHandlerTest {
    @Test
    void doesNotLogPersonalDataFromCarerEvent(CapturedOutput output) {
        UUID carerId = UUID.randomUUID();
        var event = new NewCarer(carerId, "FIRST_NAME_PRIVATE_MARKER", "LAST_NAME_PRIVATE_MARKER",
                "EMAIL_PRIVATE_MARKER", "PHONE_PRIVATE_MARKER", "LOCATION_PRIVATE_MARKER",
                "GRADE_PRIVATE_MARKER", List.of("QUALIFICATION_PRIVATE_MARKER"),
                "VISA_STATUS_PRIVATE_MARKER", 20);
        var service = mock(ViewProjectionService.class);
        var record = new ConsumerRecord<String, Object>("carer-events", 0, 0, carerId.toString(), event);
        record.headers().add("X-Correlation-Id", "corr-carer-evt-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        new CarerEventHandler(service, new EligibilityRulesEngine()).handleCarerEvent(record);

        org.junit.jupiter.api.Assertions.assertTrue(output.getOut().contains(event.getEventId()));
        assertFalse(output.getOut().contains(carerId.toString()));
        assertFalse(output.getOut().contains("FIRST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LAST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("EMAIL_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("PHONE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LOCATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("GRADE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("QUALIFICATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("VISA_STATUS_PRIVATE_MARKER"));
        org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("correlationId"));
    }

    @Test
    void updatesNumericMaxTravelDistanceAfterJsonRoundTripAndRejectsInvalidType() {
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "RN", List.of("BLS"), "London", "CITIZEN", 25);
        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of());

        var original = new CarerUpdated(carerId,
                Map.of("maxTravelDistance", Map.of("old", 25, "new", 60)), "Relocated");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), CarerUpdated.class);

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), roundTripped));

        assertEquals(60, projection.getMaxTravelDistance());
        verify(service).storeCarerData(carerId, projection);

        var invalidEvent = new CarerUpdated(carerId,
                Map.of("maxTravelDistance", Map.of("old", 60, "new", "sixty")), "Bad payload");
        assertThrows(IllegalArgumentException.class, () ->
                new CarerEventHandler(service, new EligibilityRulesEngine())
                        .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), invalidEvent)));
    }

    @Test
    void updatesCarerStatusAfterJsonRoundTripAndPreservesBookedShiftsWithoutDeletingCarerData() {
        UUID carerId = UUID.randomUUID();
        UUID bookedShiftId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "RN", List.of("BLS"), "London", "CITIZEN", 25);
        var bookedShift = new EligibleShiftDto(
                bookedShiftId, UUID.randomUUID(), null, "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);
        var openShift = new EligibleShiftDto(
                UUID.randomUUID(), UUID.randomUUID(), null, "LATE",
                LocalDateTime.of(2027, 5, 1, 18, 0), LocalDateTime.of(2027, 5, 1, 22, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(bookedShift, openShift));
        when(service.getAllBookingIds()).thenReturn(Set.of());

        var original = new CarerUpdated(carerId,
                Map.of("status", Map.of("old", "ACTIVE", "new", "SUSPENDED")), "Suspended");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), CarerUpdated.class);

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), roundTripped));

        assertEquals("SUSPENDED", projection.getStatus());
        verify(service).storeCarerData(carerId, projection);
        verify(service, never()).removeCarerProjections(carerId);
        verify(service).removeCarerFromUnbookedShiftProjections(carerId, Set.of(bookedShiftId));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EligibleShiftDto>> shiftsCaptor = ArgumentCaptor.forClass((Class<List<EligibleShiftDto>>) (Class<?>) List.class);
        verify(service).updateAvailableShiftsForCarer(eq(carerId), shiftsCaptor.capture());
        assertEquals(1, shiftsCaptor.getValue().size());
        assertEquals(bookedShiftId, shiftsCaptor.getValue().get(0).getBookingId());
        assertEquals("BOOKED", shiftsCaptor.getValue().get(0).getStatus());
    }

    @Test
    void rejectsNonStringStatusAndTreatsExplicitNullStatusAsIneligible() {
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "RN", List.of("BLS"), "London", "CITIZEN", 25);
        projection.setStatus("SUSPENDED");
        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of());

        var badStatusEvent = new CarerUpdated(carerId,
                Map.of("status", Map.of("old", "SUSPENDED", "new", 42)), "Bad payload");
        assertThrows(IllegalArgumentException.class, () ->
                new CarerEventHandler(service, new EligibilityRulesEngine())
                        .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), badStatusEvent)));

        Map<String, Object> nullStatusChange = new HashMap<>();
        nullStatusChange.put("old", "SUSPENDED");
        nullStatusChange.put("new", null);
        var nullStatusEvent = new CarerUpdated(carerId, Map.of("status", nullStatusChange), "Cleared");
        var rulesEngine = new EligibilityRulesEngine();
        new CarerEventHandler(service, rulesEngine)
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), nullStatusEvent));

        assertNull(projection.getStatus());
        var booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0));
        assertFalse(rulesEngine.isCarerEligibleForBooking(projection, booking));
    }
}
