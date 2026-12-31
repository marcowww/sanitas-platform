package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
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
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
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
    void persistsDisplayOnlyNameChangeToCarerDataAndShiftEligibleCarerHashes() {
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "OldFirst", "OldLast",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 25);
        var existingCarerDto = new EligibleCarerDto(
                carerId, ORG_A, "OldFirst", "OldLast", "London", "RN", List.of("BLS"), 25, 0.0, true);

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of(bookingId.toString()));
        when(service.getEligibleCarerForShift(bookingId, carerId)).thenReturn(existingCarerDto);

        CarerChanges changes = new CarerChanges();
        changes.setFirstName("NewFirst");
        changes.setLastName("NewLast");
        var event = new CarerUpdated(carerId, changes, "Name change", 1L, "carer-sub-1");

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), event));

        assertEquals("NewFirst", projection.getFirstName());
        assertEquals("NewLast", projection.getLastName());
        verify(service).storeCarerData(carerId, projection);

        ArgumentCaptor<EligibleCarerDto> dtoCaptor = ArgumentCaptor.forClass(EligibleCarerDto.class);
        verify(service).putEligibleCarerForShift(eq(bookingId), dtoCaptor.capture());
        assertEquals("NewFirst", dtoCaptor.getValue().getFirstName());
        assertEquals("NewLast", dtoCaptor.getValue().getLastName());
        verify(service, never()).getAvailableShiftsForCarer(any());
    }

    @Test
    void updatesCarerStatusAndRemovesOnlyOpenShiftsWhilePreservingBookedShift() {
        UUID carerId = UUID.randomUUID();
        UUID bookedShiftId = UUID.randomUUID();
        UUID openShiftId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 25);
        var bookedShift = new EligibleShiftDto(
                bookedShiftId, ORG_A, UUID.randomUUID(), null, "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);
        var openShift = new EligibleShiftDto(
                openShiftId, ORG_A, UUID.randomUUID(), null, "LATE",
                Instant.parse("2027-05-01T18:00:00Z"), Instant.parse("2027-05-01T22:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);
        var openBookingProjection = new EligibilityRulesEngine.BookingProjection(
                openShiftId, ORG_A, openShift.getFacilityId(), "LATE", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null, openShift.getStartTime(), openShift.getEndTime());

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(bookedShift, openShift));
        when(service.getAllBookingIds()).thenReturn(Set.of(bookedShiftId.toString(), openShiftId.toString()));
        when(service.getBookingData(openShiftId)).thenReturn(openBookingProjection);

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
        verify(service, never()).removeAvailableShiftForCarer(carerId, bookedShiftId);
        verify(service, atLeastOnce()).removeAvailableShiftForCarer(carerId, openShiftId);
        verify(service, atLeastOnce()).removeEligibleCarerFromShift(openShiftId, carerId);
    }

    @Test
    void newCarerNeverMatchesAlreadyBookedShift() {
        UUID newCarerId = UUID.randomUUID();
        UUID bookedShiftId = UUID.randomUUID();
        var bookedShift = new EligibilityRulesEngine.BookingProjection(
                bookedShiftId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        bookedShift.setStatus("BOOKED");
        bookedShift.setAssignedCarerId(UUID.randomUUID());

        var service = mock(ViewProjectionService.class);
        when(service.getAvailableShiftsForCarer(newCarerId)).thenReturn(List.of());
        when(service.getAllBookingIds()).thenReturn(Set.of(bookedShiftId.toString()));
        when(service.getBookingData(bookedShiftId)).thenReturn(bookedShift);

        var event = new NewCarer(newCarerId, ORG_A, "New", "Nurse",
                "London", "RN", List.of("BLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1");
        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, newCarerId.toString(), event));

        verify(service, never()).putAvailableShiftForCarer(eq(newCarerId), any());
        verify(service, never()).putEligibleCarerForShift(eq(bookedShiftId), any());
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

    @Test
    void carerReconciliationWritesManagerListOnlyWhenOpenShiftIsNotOpenToCarers() {
        UUID carerId = UUID.randomUUID();
        UUID closedToCarersShiftId = UUID.randomUUID();
        UUID openToCarersShiftId = UUID.randomUUID();

        var carer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var closedToCarersShift = new EligibilityRulesEngine.BookingProjection(
                closedToCarersShiftId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        closedToCarersShift.setStatus("OPEN");
        closedToCarersShift.setOpenToCarers(false);

        var openToCarersShift = new EligibilityRulesEngine.BookingProjection(
                openToCarersShiftId, ORG_A, UUID.randomUUID(), "NIGHT", "RN", new BigDecimal("38.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-02T20:00:00Z"), Instant.parse("2027-05-03T06:00:00Z"));
        openToCarersShift.setStatus("OPEN");
        openToCarersShift.setOpenToCarers(true);

        var staleOpenEntry = new EligibleShiftDto(
                closedToCarersShiftId, ORG_A, closedToCarersShift.getFacilityId(), null, "DAY",
                closedToCarersShift.getStartTime(), closedToCarersShift.getEndTime(), "RN",
                new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(carer);
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of(staleOpenEntry));
        when(service.getAllBookingIds()).thenReturn(Set.of(
                closedToCarersShiftId.toString(), openToCarersShiftId.toString()));
        when(service.getBookingData(closedToCarersShiftId)).thenReturn(closedToCarersShift);
        when(service.getBookingData(openToCarersShiftId)).thenReturn(openToCarersShift);

        CarerChanges changes = new CarerChanges();
        changes.setMaxTravelDistance(40);
        var updated = new CarerUpdated(carerId, changes, "Narrowed radius", 2L, "carer-sub-1");

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), updated));

        // Manager list receives both shifts; carer list receives only openToCarers=true and removes the stale closed one
        verify(service).putEligibleCarerForShift(eq(closedToCarersShiftId), any(EligibleCarerDto.class));
        verify(service).putEligibleCarerForShift(eq(openToCarersShiftId), any(EligibleCarerDto.class));
        verify(service, never()).removeEligibleCarerFromShift(closedToCarersShiftId, carerId);
        verify(service, atLeastOnce()).removeAvailableShiftForCarer(carerId, closedToCarersShiftId);
        ArgumentCaptor<EligibleShiftDto> shiftCaptor = ArgumentCaptor.forClass(EligibleShiftDto.class);
        verify(service).putAvailableShiftForCarer(eq(carerId), shiftCaptor.capture());
        assertEquals(openToCarersShiftId, shiftCaptor.getValue().getBookingId());
    }

    @Test
    void displayOnlyNameChangeRefreshesHiddenShiftEvenWhenAbsentFromCarersAvailableShifts() {
        UUID carerId = UUID.randomUUID();
        UUID hiddenShiftId = UUID.randomUUID();
        UUID unrelatedShiftId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "OldFirst", "OldLast",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 25);
        var existingCarerDto = new EligibleCarerDto(
                carerId, ORG_A, "OldFirst", "OldLast", "London", "RN", List.of("BLS"), 25, 0.0, true);

        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of(hiddenShiftId.toString(), unrelatedShiftId.toString()));
        when(service.getEligibleCarerForShift(hiddenShiftId, carerId)).thenReturn(existingCarerDto);
        when(service.getEligibleCarerForShift(unrelatedShiftId, carerId)).thenReturn(null);

        CarerChanges changes = new CarerChanges();
        changes.setFirstName("UpdatedFirst");
        var event = new CarerUpdated(carerId, changes, "Name update", 2L, "carer-sub-1");

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), event));

        ArgumentCaptor<EligibleCarerDto> dtoCaptor = ArgumentCaptor.forClass(EligibleCarerDto.class);
        verify(service).putEligibleCarerForShift(eq(hiddenShiftId), dtoCaptor.capture());
        assertEquals("UpdatedFirst", dtoCaptor.getValue().getFirstName());
        verify(service, never()).putEligibleCarerForShift(eq(unrelatedShiftId), any());
    }
}
