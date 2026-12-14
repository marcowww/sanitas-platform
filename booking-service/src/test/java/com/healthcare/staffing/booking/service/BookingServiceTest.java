package com.healthcare.staffing.booking.service;

import tools.jackson.databind.json.JsonMapper;
import com.healthcare.staffing.booking.controller.BookingController;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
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
        var request = JsonMapper.builder().build().readValue(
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

    @Test
    void getBookingThrowsResourceNotFoundExceptionWhenMissing() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> bookingService.getBooking(missingId));
    }

    @Test
    void bookCarerThrowsDomainConflictExceptionWhenNotOpen() {
        Booking booking = new Booking();
        booking.setStatus(Booking.BookingStatus.BOOKED);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(booking.getId(), UUID.randomUUID(), "admin"));
        verify(bookingRepository, never()).save(any());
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
    }

    @Test
    void updateBookingRejectsNullUpdatesMap() {
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(UUID.randomUUID(), null, "test"));
    }
}
