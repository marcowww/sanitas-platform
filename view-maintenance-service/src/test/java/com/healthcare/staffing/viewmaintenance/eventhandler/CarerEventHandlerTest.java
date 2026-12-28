package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.CarerChanges;
import com.healthcare.staffing.shared.events.carer.CarerDeleted;
import com.healthcare.staffing.shared.events.carer.CarerUpdated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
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
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class CarerEventHandlerTest {
    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void doesNotLogPersonalDataFromCarerEvent(CapturedOutput output) {
        UUID carerId = UUID.randomUUID();
        var event = new NewCarer(carerId, ORG_A, "FIRST_NAME_PRIVATE_MARKER", "LAST_NAME_PRIVATE_MARKER",
                "LOCATION_PRIVATE_MARKER", "GRADE_PRIVATE_MARKER", List.of("QUALIFICATION_PRIVATE_MARKER"),
                WorkAuthorization.UNRESTRICTED, 20, "ACTIVE", 0L, "admin-sub-1");
        var service = mock(ViewProjectionService.class);
        var record = new ConsumerRecord<String, Object>("carer-events", 0, 0, carerId.toString(), event);
        record.headers().add("X-Correlation-Id", "corr-carer-evt-1".getBytes(StandardCharsets.UTF_8));

        new CarerEventHandler(service, new EligibilityRulesEngine()).handleCarerEvent(record);

        assertTrue(output.getOut().contains(event.getEventId()));
        assertFalse(output.getOut().contains(carerId.toString()));
        assertFalse(output.getOut().contains("FIRST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LAST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LOCATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("GRADE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("QUALIFICATION_PRIVATE_MARKER"));
        assertNull(org.slf4j.MDC.get("correlationId"));
    }

    @Test
    void updatesTypedMaxTravelDistanceAndWorkAuthorizationAfterJsonRoundTrip() {
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 25);
        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of());

        CarerChanges changes = new CarerChanges();
        changes.setMaxTravelDistance(60);
        changes.setWorkAuthorization(WorkAuthorization.RESTRICTED);
        var original = new CarerUpdated(carerId, changes, "Relocated", 1L, "admin-sub-1");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), CarerUpdated.class);

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), roundTripped));

        assertEquals(60, projection.getMaxTravelDistance());
        assertEquals(WorkAuthorization.RESTRICTED, projection.getWorkAuthorization());
        verify(service).storeCarerData(carerId, projection);
    }

    @Test
    void updatesCarerStatusAfterJsonRoundTripAndPreservesBookedShiftsWithoutDeletingCarerData() {
        UUID carerId = UUID.randomUUID();
        UUID bookedShiftId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 25);
        var bookedShift = new EligibleShiftDto(
                bookedShiftId, ORG_A, UUID.randomUUID(), null, "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);
        var openShift = new EligibleShiftDto(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), null, "LATE",
                LocalDateTime.of(2027, 5, 1, 18, 0), LocalDateTime.of(2027, 5, 1, 22, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(bookedShift, openShift));
        when(service.getAllBookingIds()).thenReturn(Set.of());

        CarerChanges changes = new CarerChanges();
        changes.setStatus("SUSPENDED");
        var original = new CarerUpdated(carerId, changes, "Suspended", 1L, "admin-sub-1");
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
    void handlesCarerDeletedByPurgingAllProjectionsAndRejectsUnsupportedSchemaVersion() {
        UUID carerId = UUID.randomUUID();
        var service = mock(ViewProjectionService.class);
        var deleted = new CarerDeleted(carerId, ORG_A, 3L, "admin-sub-1");

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), deleted));
        verify(service).removeCarerProjections(carerId);

        var unsupported = new CarerDeleted(carerId, ORG_A, 3L, "admin-sub-1");
        unsupported.setSchemaVersion(0);
        assertThrows(IllegalArgumentException.class, () ->
                new CarerEventHandler(service, new EligibilityRulesEngine())
                        .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), unsupported)));
    }
}
