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
                Instant.parse("2026-12-10T09:00:00Z"),
                Instant.parse("2026-12-10T17:00:00Z"),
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
    void persistsDisplayOnlyChangesToBookingDataAndActiveCarerShiftHashes() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("25"),
                List.of("BLS"), "London", "Old notes",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        var shift = new EligibleShiftDto(
                bookingId, ORG_A, projection.getFacilityId(), null, "DAY",
                projection.getStartTime(), projection.getEndTime(), "RN",
                new BigDecimal("25"), "London", "Old notes", List.of("BLS"), "OPEN", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getEligibleCarerIdsForShift(bookingId)).thenReturn(Set.of(carerId));
        when(service.getAvailableShiftForCarer(carerId, bookingId)).thenReturn(shift);

        BookingChanges changes = new BookingChanges();
        changes.setShift("LONG_DAY");
        changes.setHourlyRate(new BigDecimal("27.1234567890123456789"));
        changes.setSpecialRequirements("Updated ICU notes");
        var original = new BookingModified(bookingId, changes, "display update", 1L, "admin-sub-1");
        var mapper = JsonMapper.builder().build();
        var event = mapper.readValue(mapper.writeValueAsBytes(original), BookingModified.class);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals("LONG_DAY", projection.getShift());
        assertEquals(new BigDecimal("27.1234567890123456789"), projection.getHourlyRate());
        assertEquals("Updated ICU notes", projection.getSpecialRequirements());
        verify(service).storeBookingData(bookingId, projection);

        ArgumentCaptor<EligibleShiftDto> shiftCaptor = ArgumentCaptor.forClass(EligibleShiftDto.class);
        verify(service).putAvailableShiftForCarer(eq(carerId), shiftCaptor.capture());
        assertEquals("LONG_DAY", shiftCaptor.getValue().getShift());
        assertEquals(new BigDecimal("27.1234567890123456789"), shiftCaptor.getValue().getHourlyRate());
        assertEquals("Updated ICU notes", shiftCaptor.getValue().getSpecialRequirements());
        verify(service, never()).removeBookingProjections(any());
    }

    @Test
    void significantChangeOnOpenBookingReconcilesHashEntriesWithoutDeletingBookingData() {
        UUID bookingId = UUID.randomUUID();
        UUID oldCarerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("25"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getEligibleCarerIdsForShift(bookingId)).thenReturn(Set.of(oldCarerId));
        when(service.getAllCarerIds()).thenReturn(Set.of());

        BookingChanges changes = new BookingChanges();
        changes.setGrade("HCA");
        changes.setHourlyRate(new BigDecimal("27"));
        var event = new BookingModified(bookingId, changes, "test", 1L, "admin-sub-1");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals(new BigDecimal("27"), projection.getHourlyRate());
        assertEquals("HCA", projection.getGrade());
        verify(service).storeBookingData(bookingId, projection);
        verify(service).removeEligibleCarerFromShift(bookingId, oldCarerId);
        verify(service).removeAvailableShiftForCarer(oldCarerId, bookingId);
        verify(service, never()).removeBookingProjections(bookingId);
    }

    @Test
    void bookingModifiedOnBookedShiftNeverReopensItForOtherCarers() {
        UUID bookingId = UUID.randomUUID();
        UUID assignedCarerId = UUID.randomUUID();
        var bookedProjection = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        bookedProjection.setStatus("BOOKED");
        bookedProjection.setAssignedCarerId(assignedCarerId);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(bookedProjection);

        BookingChanges changes = new BookingChanges();
        changes.setGrade("HCA");
        var event = new BookingModified(bookingId, changes, "late event", 2L, "admin-sub-1");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertEquals("BOOKED", bookedProjection.getStatus());
        verify(service, never()).getAllCarerIds();
        verify(service, never()).putEligibleCarerForShift(any(), any());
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
                Instant.parse("2027-05-01T08:00:00Z"),
                Instant.parse("2027-05-01T12:00:00Z"));

        var overlappingCarer = new EligibilityRulesEngine.CarerProjection(
                overlappingCarerId, ORG_A, "Overlap", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);
        var backToBackCarer = new EligibilityRulesEngine.CarerProjection(
                backToBackCarerId, ORG_A, "BackToBack", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var overlappingBookedShift = new EligibleShiftDto(
                bookedBookingId, ORG_A, UUID.randomUUID(), null, "AFTERNOON",
                Instant.parse("2027-05-01T12:00:00Z"),
                Instant.parse("2027-05-01T20:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);

        var backToBackBookedShift = new EligibleShiftDto(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), null, "LATE",
                Instant.parse("2027-05-01T14:00:00Z"),
                Instant.parse("2027-05-01T22:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(openBookingId)).thenReturn(openBooking);
        when(service.getEligibleCarerIdsForShift(openBookingId)).thenReturn(Set.of());
        when(service.getAllCarerIds()).thenReturn(Set.of(overlappingCarerId.toString(), backToBackCarerId.toString()));
        when(service.getCarerData(overlappingCarerId)).thenReturn(overlappingCarer);
        when(service.getCarerData(backToBackCarerId)).thenReturn(backToBackCarer);
        when(service.getAvailableShiftsForCarer(overlappingCarerId)).thenReturn(List.of(overlappingBookedShift));
        when(service.getAvailableShiftsForCarer(backToBackCarerId)).thenReturn(List.of(backToBackBookedShift));

        BookingChanges changes = new BookingChanges();
        changes.setStartTime(Instant.parse("2027-05-01T10:00:00Z"));
        changes.setEndTime(Instant.parse("2027-05-01T14:00:00Z"));
        var timeMove = new BookingModified(openBookingId, changes, "Moved shift", 1L, "admin-sub-1");

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, openBookingId.toString(), timeMove));

        ArgumentCaptor<EligibleCarerDto> carerCaptor = ArgumentCaptor.forClass(EligibleCarerDto.class);
        verify(service).putEligibleCarerForShift(eq(openBookingId), carerCaptor.capture());
        assertEquals(backToBackCarerId, carerCaptor.getValue().getCarerId());
        verify(service, never()).putAvailableShiftForCarer(eq(overlappingCarerId), any());
        verify(service).putAvailableShiftForCarer(eq(backToBackCarerId), any());
    }

    @Test
    void pulloutRestoresOpenBookingEvenWithZeroCurrentEligibleCarersAndNeverRestoresBookedShift() {
        UUID pulledOutBookingId = UUID.randomUUID();
        UUID openZeroCarerBookingId = UUID.randomUUID();
        UUID bookedOtherBookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        var pulledOut = new EligibilityRulesEngine.BookingProjection(
                pulledOutBookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        pulledOut.setStatus("BOOKED");
        pulledOut.setAssignedCarerId(carerId);

        var openWithZeroCarers = new EligibilityRulesEngine.BookingProjection(
                openZeroCarerBookingId, ORG_A, UUID.randomUUID(), "DAY_OVERLAP", "RN", new BigDecimal("36.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T10:00:00Z"), Instant.parse("2027-05-01T18:00:00Z"));
        openWithZeroCarers.setStatus("OPEN");

        var bookedToSomeoneElse = new EligibilityRulesEngine.BookingProjection(
                bookedOtherBookingId, ORG_A, UUID.randomUUID(), "DAY_BOOKED", "RN", new BigDecimal("37.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T10:00:00Z"), Instant.parse("2027-05-01T18:00:00Z"));
        bookedToSomeoneElse.setStatus("BOOKED");
        bookedToSomeoneElse.setAssignedCarerId(UUID.randomUUID());

        var carer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(pulledOutBookingId)).thenReturn(pulledOut);
        when(service.getBookingData(openZeroCarerBookingId)).thenReturn(openWithZeroCarers);
        when(service.getBookingData(bookedOtherBookingId)).thenReturn(bookedToSomeoneElse);
        when(service.getCarerData(carerId)).thenReturn(carer);
        when(service.getAllCarerIds()).thenReturn(Set.of(carerId.toString()));
        when(service.getAllBookingIds()).thenReturn(Set.of(
                pulledOutBookingId.toString(),
                openZeroCarerBookingId.toString(),
                bookedOtherBookingId.toString()));
        // Zero eligible carers on openZeroCarerBookingId — RM-07 fix must still restore it!
        when(service.getEligibleCarerIdsForShift(any())).thenReturn(Set.of());
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of());

        var pulloutEvent = new BookingPullout(pulledOutBookingId, carerId, "Sick", 2L, "carer-sub-1");
        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, pulledOutBookingId.toString(), pulloutEvent));

        assertEquals("OPEN", pulledOut.getStatus());
        assertNull(pulledOut.getAssignedCarerId());
        verify(service).putEligibleCarerForShift(eq(openZeroCarerBookingId), any(EligibleCarerDto.class));
        verify(service, never()).putEligibleCarerForShift(eq(bookedOtherBookingId), any(EligibleCarerDto.class));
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
                Instant.parse("2027-05-01T08:00:00Z"),
                Instant.parse("2027-05-01T16:00:00Z"));
        var foreignCarer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_B, "Foreign", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(booking);
        when(service.getCarerData(carerId)).thenReturn(foreignCarer);

        var event = new BookingBooked(bookingId, carerId, 1L, "admin-sub-1");
        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        verify(service, never()).putAvailableShiftForCarer(any(), any());
        verify(service, never()).clearEligibleCarersForShift(any());
    }

    @Test
    void openToCarersChangedFalseHidesShiftFromCarersWhileKeepingManagersEligibleList() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        var openShift = new EligibleShiftDto(
                bookingId, ORG_A, projection.getFacilityId(), null, "DAY",
                projection.getStartTime(), projection.getEndTime(), "RN",
                new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getEligibleCarerIdsForShift(bookingId)).thenReturn(Set.of(carerId));
        when(service.getAllCarerIds()).thenReturn(Set.of(carerId.toString()));
        when(service.getAvailableShiftForCarer(carerId, bookingId)).thenReturn(openShift);

        var event = new BookingOpenToCarersChanged(bookingId, false, 2L, "SYSTEM:booking-service");
        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));

        assertFalse(projection.isOpenToCarers());
        assertEquals(2L, projection.getOpenToCarersVersion());
        verify(service).storeBookingData(bookingId, projection);
        verify(service).removeAvailableShiftForCarer(carerId, bookingId);
        verify(service, never()).clearEligibleCarersForShift(bookingId);
        verify(service, never()).removeEligibleCarerFromShift(eq(bookingId), any());
    }

    @Test
    void openToCarersChangedTrueRestoresShiftToCarersAndIgnoresStaleVersions() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        projection.setOpenToCarers(false);
        projection.setOpenToCarersVersion(2L);

        var carer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(projection);
        when(service.getEligibleCarerIdsForShift(bookingId)).thenReturn(Set.of(carerId));
        when(service.getAllCarerIds()).thenReturn(Set.of(carerId.toString()));
        when(service.getCarerData(carerId)).thenReturn(carer);
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of());

        var handler = new BookingEventHandler(service, new EligibilityRulesEngine());
        handler.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 0, bookingId.toString(),
                new BookingOpenToCarersChanged(bookingId, true, 3L, "SYSTEM:booking-service")));

        assertTrue(projection.isOpenToCarers());
        assertEquals(3L, projection.getOpenToCarersVersion());
        verify(service).putAvailableShiftForCarer(eq(carerId), any(EligibleShiftDto.class));
        verify(service).putEligibleCarerForShift(eq(bookingId), any(EligibleCarerDto.class));

        // Stale older version must be ignored completely
        clearInvocations(service);
        handler.handleBookingEvent(new ConsumerRecord<>(
                "booking-events", 0, 1, bookingId.toString(),
                new BookingOpenToCarersChanged(bookingId, false, 2L, "SYSTEM:booking-service")));

        assertTrue(projection.isOpenToCarers());
        assertEquals(3L, projection.getOpenToCarersVersion());
        verify(service, never()).storeBookingData(any(), any());
        verify(service, never()).removeAvailableShiftForCarer(any(), any());
    }

    @Test
    void openToCarersChangedOnBookedShiftStoresMarkWithoutResurrectingCarerLists() {
        UUID bookingId = UUID.randomUUID();
        var booked = new EligibilityRulesEngine.BookingProjection(
                bookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        booked.setStatus("BOOKED");
        booked.setAssignedCarerId(UUID.randomUUID());
        booked.setOpenToCarers(false);
        booked.setOpenToCarersVersion(2L);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookingId)).thenReturn(booked);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>(
                        "booking-events", 0, 0, bookingId.toString(),
                        new BookingOpenToCarersChanged(bookingId, true, 4L, "SYSTEM:booking-service")));

        assertTrue(booked.isOpenToCarers());
        assertEquals(4L, booked.getOpenToCarersVersion());
        verify(service).storeBookingData(bookingId, booked);
        verify(service, never()).putAvailableShiftForCarer(any(), any());
        verify(service, never()).putEligibleCarerForShift(any(), any());
        verify(service, never()).removeAvailableShiftForCarer(any(), any());
    }

    @Test
    void pulloutPreservesClosedToCarersMarkAndFreedWindowRespectsClosedOtherShift() {
        UUID pulledOutBookingId = UUID.randomUUID();
        UUID closedOtherBookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        var pulledOut = new EligibilityRulesEngine.BookingProjection(
                pulledOutBookingId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        pulledOut.setStatus("BOOKED");
        pulledOut.setAssignedCarerId(carerId);
        pulledOut.setOpenToCarers(false);
        pulledOut.setOpenToCarersVersion(2L);

        var closedOther = new EligibilityRulesEngine.BookingProjection(
                closedOtherBookingId, ORG_A, UUID.randomUUID(), "DAY_OTHER", "RN", new BigDecimal("36.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T10:00:00Z"), Instant.parse("2027-05-01T18:00:00Z"));
        closedOther.setStatus("OPEN");
        closedOther.setOpenToCarers(false);
        closedOther.setOpenToCarersVersion(1L);

        var carer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(pulledOutBookingId)).thenReturn(pulledOut);
        when(service.getBookingData(closedOtherBookingId)).thenReturn(closedOther);
        when(service.getCarerData(carerId)).thenReturn(carer);
        when(service.getAllCarerIds()).thenReturn(Set.of(carerId.toString()));
        when(service.getAllBookingIds()).thenReturn(Set.of(
                pulledOutBookingId.toString(),
                closedOtherBookingId.toString()));
        when(service.getEligibleCarerIdsForShift(any())).thenReturn(Set.of());
        when(service.getAvailableShiftsForCarer(carerId)).thenReturn(List.of());

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>(
                        "booking-events", 0, 0, pulledOutBookingId.toString(),
                        new BookingPullout(pulledOutBookingId, carerId, "Undo failed accept", 3L, "SYSTEM:reconciler")));

        assertEquals("OPEN", pulledOut.getStatus());
        assertFalse(pulledOut.isOpenToCarers());
        verify(service).putEligibleCarerForShift(eq(pulledOutBookingId), any(EligibleCarerDto.class));
        verify(service).putEligibleCarerForShift(eq(closedOtherBookingId), any(EligibleCarerDto.class));
        verify(service, never()).putAvailableShiftForCarer(eq(carerId), any());
    }

    @Test
    void legacyBookingProjectionJsonWithoutOpenToCarersDefaultsToTrue() {
        String legacyJson = """
                {
                  "bookingId": "33333333-3333-3333-3333-333333333333",
                  "organisationId": "11111111-1111-1111-1111-111111111111",
                  "facilityId": "44444444-4444-4444-4444-444444444444",
                  "shift": "DAY",
                  "grade": "RN",
                  "hourlyRate": 35.00,
                  "location": "London",
                  "startTime": "2027-05-01T08:00:00Z",
                  "endTime": "2027-05-01T16:00:00Z",
                  "status": "OPEN"
                }
                """;
        var mapper = JsonMapper.builder().build();
        var deserialized = mapper.readValue(legacyJson, EligibilityRulesEngine.BookingProjection.class);
        assertTrue(deserialized.isOpenToCarers());
        assertEquals(-1L, deserialized.getOpenToCarersVersion());
    }

    @Test
    void bookingBookedRemovesCarerFromHiddenOverlappingShiftManagersList() {
        UUID bookedShiftId = UUID.randomUUID();
        UUID hiddenOverlappingShiftId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        var bookedShift = new EligibilityRulesEngine.BookingProjection(
                bookedShiftId, ORG_A, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"));
        var hiddenOverlappingShift = new EligibilityRulesEngine.BookingProjection(
                hiddenOverlappingShiftId, ORG_A, UUID.randomUUID(), "DAY_OVERLAP", "RN", new BigDecimal("36.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-05-01T10:00:00Z"), Instant.parse("2027-05-01T18:00:00Z"));
        hiddenOverlappingShift.setStatus("OPEN");
        hiddenOverlappingShift.setOpenToCarers(false);

        var carer = new EligibilityRulesEngine.CarerProjection(
                carerId, ORG_A, "Synthetic", "Nurse",
                "RN", List.of("BLS"), "London", WorkAuthorization.UNRESTRICTED, 50);

        var service = mock(ViewProjectionService.class);
        when(service.getBookingData(bookedShiftId)).thenReturn(bookedShift);
        when(service.getBookingData(hiddenOverlappingShiftId)).thenReturn(hiddenOverlappingShift);
        when(service.getCarerData(carerId)).thenReturn(carer);
        when(service.getEligibleCarerIdsForShift(bookedShiftId)).thenReturn(Set.of(carerId));
        when(service.getAllBookingIds()).thenReturn(Set.of(
                bookedShiftId.toString(), hiddenOverlappingShiftId.toString()));
        // Hidden shift is absent from AvailableShiftsPerCarer
        when(service.getAvailableShiftForCarer(carerId, hiddenOverlappingShiftId)).thenReturn(null);

        new BookingEventHandler(service, new EligibilityRulesEngine())
                .handleBookingEvent(new ConsumerRecord<>(
                        "booking-events", 0, 0, bookedShiftId.toString(),
                        new BookingBooked(bookedShiftId, carerId, 2L, "fm-sub-1")));

        verify(service).removeEligibleCarerFromShift(hiddenOverlappingShiftId, carerId);
    }
}
