package com.healthcare.staffing.booking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.healthcare.staffing.booking.controller.BookingController;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.events.booking.BookingInvited;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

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
        // Arrange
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

        // Act
        Booking result = bookingService.createBooking(facilityId, shift, startTime, endTime,
                                                     grade, hourlyRate, location, specialRequirements, requiredQualifications);

        // Assert
        assertNotNull(result);
        assertEquals(facilityId, result.getFacilityId());
        assertEquals(shift, result.getShift());
        assertEquals(grade, result.getGrade());
        assertEquals(Booking.BookingStatus.OPEN, result.getStatus());

        verify(bookingRepository).save(any(Booking.class));
        verify(kafkaTemplate).send(anyString(), anyString(), any());
    }

    @Test
    void cancelBooking_ShouldUpdateStatusAndEmitEvent() {
        // Arrange
        UUID bookingId = UUID.randomUUID();
        Booking existingBooking = new Booking();
        existingBooking.setId(bookingId);
        existingBooking.setStatus(Booking.BookingStatus.OPEN);

        when(bookingRepository.findById(bookingId)).thenReturn(java.util.Optional.of(existingBooking));
        when(bookingRepository.save(any(Booking.class))).thenReturn(existingBooking);

        // Act
        bookingService.cancelBooking(bookingId, "No longer needed", "admin");

        // Assert
        assertEquals(Booking.BookingStatus.CANCELLED, existingBooking.getStatus());
        verify(bookingRepository).save(existingBooking);
        verify(kafkaTemplate).send(anyString(), anyString(), any());
    }

    @Test
    void inviteCarerPersistsPendingInvitationAndEmitsEvent() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(booking)).thenReturn(booking);

        Booking result = bookingService.inviteCarer(bookingId, carerId, "provider-demo");

        assertSame(booking, result);
        assertEquals(Booking.BookingStatus.INVITED, booking.getStatus());
        assertEquals(carerId, booking.getInvitedCarerId());
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(bookingId.toString()), event.capture());
        BookingInvited invited = assertInstanceOf(BookingInvited.class, event.getValue());
        assertEquals(carerId, invited.getCarerId());
        assertEquals("provider-demo", invited.getInvitedBy());
    }

    @Test
    void retryingSameInvitationDoesNotEmitDuplicateEvent() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        booking.setStatus(Booking.BookingStatus.INVITED);
        booking.setInvitedCarerId(carerId);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertSame(booking, bookingService.inviteCarer(bookingId, carerId, "provider-demo"));

        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void invitationCannotReplaceAnotherPendingInvitation() {
        UUID bookingId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        booking.setStatus(Booking.BookingStatus.INVITED);
        booking.setInvitedCarerId(UUID.randomUUID());
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThrows(BookingService.BookingConflictException.class,
                () -> bookingService.inviteCarer(bookingId, UUID.randomUUID(), "provider-demo"));

        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void invitationCannotBeAcceptedByDifferentCarer() {
        UUID bookingId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        booking.setStatus(Booking.BookingStatus.INVITED);
        booking.setInvitedCarerId(UUID.randomUUID());
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThrows(BookingService.BookingConflictException.class,
                () -> bookingService.bookCarer(bookingId, UUID.randomUUID(), "professional-demo"));

        assertEquals(Booking.BookingStatus.INVITED, booking.getStatus());
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void acceptingInvitationBooksInvitedCarerAndClearsPendingState() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        booking.setStatus(Booking.BookingStatus.INVITED);
        booking.setInvitedCarerId(carerId);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(booking)).thenReturn(booking);

        bookingService.acceptInvitation(bookingId, carerId, "professional-demo");

        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());
        assertEquals(carerId, booking.getAssignedCarerId());
        assertNull(booking.getInvitedCarerId());
        verify(kafkaTemplate).send(anyString(), anyString(), any());
    }

    @Test
    void acceptingWithoutPendingInvitationIsRejected() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThrows(BookingService.BookingConflictException.class,
                () -> bookingService.acceptInvitation(bookingId, carerId, "professional-demo"));

        assertEquals(Booking.BookingStatus.OPEN, booking.getStatus());
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void retryingConfirmedAcceptanceDoesNotEmitDuplicateBookingEvent() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Booking booking = new Booking();
        booking.setId(bookingId);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(carerId);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        bookingService.acceptInvitation(bookingId, carerId, "professional-demo");

        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    static Stream<Arguments> numericRates() {
        return Stream.of(
                Arguments.of(27, new BigDecimal("27.00")),
                Arguments.of(27.5, new BigDecimal("27.50")),
                Arguments.of(new BigDecimal("27.50"), new BigDecimal("27.50"))
        );
    }

    @ParameterizedTest
    @MethodSource("numericRates")
    void updateBookingAcceptsJsonNumberRates(Number input, BigDecimal expected) {
        Booking booking = new Booking();
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.save(booking)).thenReturn(booking);

        bookingService.updateBooking(booking.getId(), Map.of("hourlyRate", input), "test");

        assertEquals(expected, booking.getHourlyRate());
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), event.capture());
        BookingModified modified = assertInstanceOf(BookingModified.class, event.getValue());
        assertEquals(Map.of("old", new BigDecimal("25"), "new", expected),
                modified.getChangedFields().get("hourlyRate"));
    }

    @Test
    void updateBookingRejectsNonNumericRate() {
        Booking booking = new Booking();
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(InvalidHourlyRateException.class,
                () -> bookingService.updateBooking(booking.getId(), Map.of("hourlyRate", "27.5"), "test"));
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void updateRequestPreservesDecimalPrecision() throws Exception {
        var request = new ObjectMapper().readValue(
                "{\"updates\":{\"hourlyRate\":27.1234567890123456789}}",
                BookingController.UpdateBookingRequest.class);
        assertEquals(new BigDecimal("27.1234567890123456789"), request.getUpdates().get("hourlyRate"));
    }

    @Test
    void updateBookingRejectsRateThatDatabaseWouldRound() {
        Booking booking = new Booking();
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(InvalidHourlyRateException.class, () -> bookingService.updateBooking(
                booking.getId(), Map.of("hourlyRate", new BigDecimal("27.501")), "test"));
        assertEquals(new BigDecimal("25"), booking.getHourlyRate());
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }
}
