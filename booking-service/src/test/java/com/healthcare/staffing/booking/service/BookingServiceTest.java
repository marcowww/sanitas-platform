package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.controller.BookingController;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingService = new BookingService(bookingRepository, kafkaTemplate);
    }

    @Test
    void createBooking_ShouldCreateBookingAndEmitEvent() {
        UUID facilityId = UUID.randomUUID();
        String shift = "DAY";
        LocalDateTime startTime = LocalDateTime.now().plusDays(1);
        LocalDateTime endTime = startTime.plusHours(8);
        String grade = "RN";
        BigDecimal hourlyRate = new BigDecimal("35.00");
        String location = "London";
        String specialRequirements = "ICU experience required";
        List<String> requiredQualifications = List.of("BLS", "ACLS");

        Booking savedBooking = new Booking(facilityId, shift, startTime, endTime,
                                          grade, hourlyRate, location, specialRequirements, requiredQualifications);

        when(bookingRepository.save(any(Booking.class))).thenReturn(savedBooking);

        Booking result = bookingService.createBooking(facilityId, shift, startTime, endTime,
                                                     grade, hourlyRate, location, specialRequirements, requiredQualifications);

        assertNotNull(result);
        assertEquals(facilityId, result.getFacilityId());
        assertEquals(shift, result.getShift());
        assertEquals(grade, result.getGrade());
        assertEquals(Booking.BookingStatus.OPEN, result.getStatus());

        verify(bookingRepository).save(any(Booking.class));
        verify(kafkaTemplate).send(anyString(), anyString(), any());
    }

    @Test
    void createBookingRejectsInvalidTimeRangeAndNonPositiveRate() {
        LocalDateTime start = LocalDateTime.of(2027, 5, 1, 16, 0);
        assertThrows(DomainValidationException.class, () -> bookingService.createBooking(
                UUID.randomUUID(), "DAY", start, start, "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));
        assertThrows(DomainValidationException.class, () -> bookingService.createBooking(
                UUID.randomUUID(), "DAY", start, start.minusHours(1), "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));
        assertThrows(InvalidHourlyRateException.class, () -> bookingService.createBooking(
                UUID.randomUUID(), "DAY", start, start.plusHours(8), "RN", BigDecimal.ZERO, "London", null, List.of("BLS")));
        verifyNoInteractions(bookingRepository, kafkaTemplate);
    }

    @Test
    void cancelBooking_FromOpenAndBooked_CancelsAndReleasesAssignedCarer() {
        UUID openId = UUID.randomUUID();
        Booking openBooking = new Booking();
        openBooking.setId(openId);
        openBooking.setStatus(Booking.BookingStatus.OPEN);
        when(bookingRepository.findById(openId)).thenReturn(Optional.of(openBooking));
        when(bookingRepository.saveAndFlush(openBooking)).thenReturn(openBooking);

        bookingService.cancelBooking(openId, "No longer needed", "admin");

        assertEquals(Booking.BookingStatus.CANCELLED, openBooking.getStatus());
        assertNull(openBooking.getAssignedCarerId());
        verify(bookingRepository).saveAndFlush(openBooking);
        ArgumentCaptor<Object> openCancelCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(openId.toString()), openCancelCaptor.capture());
        BookingCancelled openEvent = assertInstanceOf(BookingCancelled.class, openCancelCaptor.getValue());
        assertNull(openEvent.getPreviouslyAssignedCarerId());

        UUID bookedId = UUID.randomUUID();
        UUID assignedCarerId = UUID.randomUUID();
        Booking bookedBooking = new Booking();
        bookedBooking.setId(bookedId);
        bookedBooking.setStatus(Booking.BookingStatus.BOOKED);
        bookedBooking.setAssignedCarerId(assignedCarerId);
        when(bookingRepository.findById(bookedId)).thenReturn(Optional.of(bookedBooking));
        when(bookingRepository.saveAndFlush(bookedBooking)).thenReturn(bookedBooking);

        bookingService.cancelBooking(bookedId, "Ward closed", "hospital-manager");

        assertEquals(Booking.BookingStatus.CANCELLED, bookedBooking.getStatus());
        assertNull(bookedBooking.getAssignedCarerId());
        verify(bookingRepository).saveAndFlush(bookedBooking);
        ArgumentCaptor<Object> bookedCancelCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(bookedId.toString()), bookedCancelCaptor.capture());
        BookingCancelled bookedEvent = assertInstanceOf(BookingCancelled.class, bookedCancelCaptor.getValue());
        assertEquals(assignedCarerId, bookedEvent.getPreviouslyAssignedCarerId());
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"CANCELLED", "COMPLETED"})
    void cancelBookingRejectsTerminalStatuses(Booking.BookingStatus status) {
        Booking booking = new Booking();
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.cancelBooking(booking.getId(), "Duplicate cancel", "admin"));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"BOOKED", "CANCELLED", "COMPLETED"})
    void bookCarerRejectsNonOpenStatuses(Booking.BookingStatus status) {
        Booking booking = new Booking();
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(booking.getId(), UUID.randomUUID(), "admin"));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void bookCarerDoesNotEmitKafkaEventWhenOptimisticLockFailsOnFlush() {
        Booking booking = new Booking();
        booking.setStatus(Booking.BookingStatus.OPEN);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking))
                .thenThrow(new ObjectOptimisticLockingFailureException(Booking.class, booking.getId()));

        assertThrows(ObjectOptimisticLockingFailureException.class,
                () -> bookingService.bookCarer(booking.getId(), UUID.randomUUID(), "admin"));
        verify(bookingRepository).saveAndFlush(booking);
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void pulloutCarerFromBookedReopensBookingAndEmitsEvent() {
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(carerId);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        bookingService.pulloutCarer(booking.getId(), carerId, "Sickness", "carer");

        assertEquals(Booking.BookingStatus.OPEN, booking.getStatus());
        assertNull(booking.getAssignedCarerId());
        verify(bookingRepository).saveAndFlush(booking);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), any(BookingPullout.class));
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"OPEN", "CANCELLED", "COMPLETED"})
    void pulloutCarerRejectsNonBookedStatuses(Booking.BookingStatus status) {
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setStatus(status);
        booking.setAssignedCarerId(status == Booking.BookingStatus.COMPLETED ? carerId : null);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.pulloutCarer(booking.getId(), carerId, "reason", "admin"));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void pulloutCarerThrowsDomainConflictExceptionWhenCarerNotAssigned() {
        Booking booking = new Booking();
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(UUID.randomUUID());
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.pulloutCarer(booking.getId(), UUID.randomUUID(), "reason", "admin"));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    @Test
    void completeBookingFromBookedMarksCompletedPreservesAssignedCarerAndEmitsEvent() {
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(carerId);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        Booking completed = bookingService.completeBooking(booking.getId());

        assertEquals(Booking.BookingStatus.COMPLETED, completed.getStatus());
        assertEquals(carerId, completed.getAssignedCarerId());
        verify(bookingRepository).saveAndFlush(booking);
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingCompleted completedEvent = assertInstanceOf(BookingCompleted.class, eventCaptor.getValue());
        assertEquals(booking.getId(), completedEvent.getBookingId());
        assertEquals(carerId, completedEvent.getAssignedCarerId());
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"OPEN", "CANCELLED", "COMPLETED"})
    void completeBookingRejectsNonBookedStatuses(Booking.BookingStatus status) {
        Booking booking = new Booking();
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class, () -> bookingService.completeBooking(booking.getId()));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    @Test
    void completeBookingThrowsNotFoundWhenMissing() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> bookingService.completeBooking(missingId));
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"BOOKED", "CANCELLED", "COMPLETED"})
    void updateBookingRejectsNonOpenStatuses(Booking.BookingStatus status) {
        Booking booking = new Booking();
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        BookingUpdates updates = new BookingUpdates();
        updates.setSpecialRequirements("Updated notes");

        assertThrows(DomainConflictException.class,
                () -> bookingService.updateBooking(booking.getId(), updates, "edit"));
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void updateBookingSupportsStartAndEndTimeUpdatesOnOpenBookingsAndValidatesRange() {
        LocalDateTime initialStart = LocalDateTime.of(2027, 5, 1, 8, 0);
        LocalDateTime initialEnd = LocalDateTime.of(2027, 5, 1, 16, 0);
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY", initialStart, initialEnd,
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        // Reject updating only startTime to be >= existing endTime
        BookingUpdates invalidStart = new BookingUpdates();
        invalidStart.setStartTime(initialEnd);
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(booking.getId(), invalidStart, "bad time"));

        // Reject updating only endTime to be <= existing startTime
        BookingUpdates invalidEnd = new BookingUpdates();
        invalidEnd.setEndTime(initialStart.minusHours(1));
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(booking.getId(), invalidEnd, "bad time"));

        // Valid time update
        LocalDateTime newStart = LocalDateTime.of(2027, 5, 1, 9, 0);
        LocalDateTime newEnd = LocalDateTime.of(2027, 5, 1, 17, 0);
        BookingUpdates validUpdate = new BookingUpdates();
        validUpdate.setStartTime(newStart);
        validUpdate.setEndTime(newEnd);

        Booking updated = bookingService.updateBooking(booking.getId(), validUpdate, "Shift time shifted");
        assertEquals(newStart, updated.getStartTime());
        assertEquals(newEnd, updated.getEndTime());
        verify(bookingRepository).saveAndFlush(booking);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingModified modified = assertInstanceOf(BookingModified.class, eventCaptor.getValue());
        assertEquals(Map.of("old", initialStart, "new", newStart), modified.getChangedFields().get("startTime"));
        assertEquals(Map.of("old", initialEnd, "new", newEnd), modified.getChangedFields().get("endTime"));
    }

    static Stream<Arguments> numericRates() {
        return Stream.of(
                Arguments.of(new BigDecimal("27"), new BigDecimal("27.00")),
                Arguments.of(new BigDecimal("27.5"), new BigDecimal("27.50")),
                Arguments.of(new BigDecimal("27.50"), new BigDecimal("27.50"))
        );
    }

    @ParameterizedTest
    @MethodSource("numericRates")
    void updateBookingAcceptsTypedDecimalRates(BigDecimal input, BigDecimal expected) {
        Booking booking = new Booking();
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        BookingUpdates updates = new BookingUpdates();
        updates.setHourlyRate(input);
        bookingService.updateBooking(booking.getId(), updates, "test");

        assertEquals(expected, booking.getHourlyRate());
        verify(bookingRepository).saveAndFlush(booking);
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), event.capture());
        BookingModified modified = assertInstanceOf(BookingModified.class, event.getValue());
        assertEquals(Map.of("old", new BigDecimal("25"), "new", expected),
                modified.getChangedFields().get("hourlyRate"));
    }

    @Test
    void updateRequestPreservesDecimalPrecisionAndRejectsQuotedStringOrUnknownField() {
        JsonMapper mapper = JsonMapper.builder().build();
        var request = mapper.readValue(
                "{\"updates\":{\"hourlyRate\":27.1234567890123456789}}",
                BookingController.UpdateBookingRequest.class);
        assertEquals(new BigDecimal("27.1234567890123456789"), request.getUpdates().getHourlyRate());

        DatabindException stringRateEx = assertThrows(DatabindException.class, () -> mapper.readValue(
                "{\"updates\":{\"hourlyRate\":\"27.50\"}}",
                BookingController.UpdateBookingRequest.class));
        assertInstanceOf(DomainValidationException.class, stringRateEx.getCause());

        DatabindException unknownFieldEx = assertThrows(DatabindException.class, () -> mapper.readValue(
                "{\"updates\":{\"unexpectedField\":\"bad\"}}",
                BookingController.UpdateBookingRequest.class));
        assertInstanceOf(DomainValidationException.class, unknownFieldEx.getCause());
    }

    @Test
    void updateBookingRejectsRateThatDatabaseWouldRoundOrIsNonPositive() {
        Booking booking = new Booking();
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        BookingUpdates threeDecimals = new BookingUpdates();
        threeDecimals.setHourlyRate(new BigDecimal("27.501"));
        assertThrows(InvalidHourlyRateException.class,
                () -> bookingService.updateBooking(booking.getId(), threeDecimals, "test"));

        BookingUpdates nonPositive = new BookingUpdates();
        nonPositive.setHourlyRate(new BigDecimal("-5.00"));
        assertThrows(InvalidHourlyRateException.class,
                () -> bookingService.updateBooking(booking.getId(), nonPositive, "test"));

        assertEquals(new BigDecimal("25"), booking.getHourlyRate());
        verify(bookingRepository, never()).save(any());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void getBookingsReturnsPaginatedResponseDtos() {
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 5, 1, 8, 0), LocalDateTime.of(2027, 5, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
        when(bookingRepository.findAll(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(booking)));

        PageResponse<BookingResponse> page = bookingService.getBookings(0, 10);

        assertEquals(1, page.content().size());
        assertEquals(booking.getId(), page.content().get(0).id());
        assertEquals(1L, page.totalElements());
        assertTrue(page.first());
        assertTrue(page.last());
    }

    @Test
    void getBookingThrowsResourceNotFoundExceptionWhenMissing() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> bookingService.getBooking(missingId));
    }

    @Test
    void updateBookingRejectsNullUpdates() {
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(UUID.randomUUID(), null, "test"));
    }
}
