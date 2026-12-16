package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@DataJpaTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking_test_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class BookingRepositoryJpaTest {

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void persistsAndReloadsBookingFromDatabaseUnderHibernate7AndSpringBoot4() {
        UUID facilityId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 3, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 3, 1, 20, 0);

        Booking booking = new Booking(
                facilityId, "DAY", start, end, "RN",
                new BigDecimal("42.50"), "London", "Synthetic ICU", List.of("BLS", "ACLS"));

        Booking saved = bookingRepository.saveAndFlush(booking);
        entityManager.clear();

        Booking reloaded = bookingRepository.findById(saved.getId()).orElseThrow();

        assertEquals(facilityId, reloaded.getFacilityId());
        assertEquals(new BigDecimal("42.50"), reloaded.getHourlyRate());
        assertEquals(Booking.BookingStatus.OPEN, reloaded.getStatus());
        assertEquals(List.of("BLS", "ACLS"), reloaded.getRequiredQualifications());
        assertEquals(0L, reloaded.getVersion());
    }

    @Test
    void initializesVersionToZeroOnPersistAndIncrementsOnUpdate() {
        Booking booking = new Booking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 3, 5, 8, 0), LocalDateTime.of(2027, 3, 5, 16, 0),
                "RN", new BigDecimal("42.50"), "London", null, List.of("BLS"));
        assertNull(booking.getVersion(), "Transient booking version must stay null so JPA persists instead of merging");

        Booking persisted = bookingRepository.saveAndFlush(booking);
        assertEquals(0L, persisted.getVersion());
        entityManager.clear();

        Booking loadedV0 = bookingRepository.findById(persisted.getId()).orElseThrow();
        assertEquals(0L, loadedV0.getVersion());

        UUID carerId = UUID.randomUUID();
        loadedV0.setAssignedCarerId(carerId);
        loadedV0.setStatus(Booking.BookingStatus.BOOKED);
        Booking savedV1 = bookingRepository.saveAndFlush(loadedV0);
        assertEquals(1L, savedV1.getVersion());
        entityManager.clear();

        Booking loadedV1 = bookingRepository.findById(persisted.getId()).orElseThrow();
        assertEquals(1L, loadedV1.getVersion());

        loadedV1.setStatus(Booking.BookingStatus.COMPLETED);
        Booking savedV2 = bookingRepository.saveAndFlush(loadedV1);
        assertEquals(2L, savedV2.getVersion());
        entityManager.clear();

        Booking loadedV2 = bookingRepository.findById(persisted.getId()).orElseThrow();
        assertEquals(2L, loadedV2.getVersion());
    }

    @Test
    void updatesElementCollectionQualificationsRepeatedlyWithoutUnsupportedOperation() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = new BookingService(bookingRepository, kafkaTemplate);

        Booking created = bookingService.createBooking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 3, 2, 8, 0), LocalDateTime.of(2027, 3, 2, 16, 0),
                "RN", new BigDecimal("40.00"), "London", null, List.of("BLS", "ACLS"));
        entityManager.flush();
        entityManager.clear();

        BookingUpdates firstUpdate = new BookingUpdates();
        firstUpdate.setRequiredQualifications(List.of("BLS", "ICU"));
        bookingService.updateBooking(created.getId(), firstUpdate, "first change");
        entityManager.flush();
        entityManager.clear();

        BookingUpdates secondUpdate = new BookingUpdates();
        secondUpdate.setRequiredQualifications(List.of("FIRST_AID"));
        bookingService.updateBooking(created.getId(), secondUpdate, "second change");
        entityManager.flush();
        entityManager.clear();

        Booking reloaded = bookingRepository.findById(created.getId()).orElseThrow();
        assertEquals(List.of("FIRST_AID"), reloaded.getRequiredQualifications());
    }

    @Test
    void persistsFullBookingStateMachineLifecycleUnderFlywayConstraints() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = new BookingService(bookingRepository, kafkaTemplate);
        UUID carerId = UUID.randomUUID();

        // OPEN -> update times -> BOOKED -> pullout (OPEN) -> BOOKED -> COMPLETED
        Booking booking = bookingService.createBooking(
                UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 4, 1, 8, 0), LocalDateTime.of(2027, 4, 1, 16, 0),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        entityManager.flush();
        entityManager.clear();

        BookingUpdates timeUpdate = new BookingUpdates();
        timeUpdate.setStartTime(LocalDateTime.of(2027, 4, 1, 9, 0));
        timeUpdate.setEndTime(LocalDateTime.of(2027, 4, 1, 17, 0));
        bookingService.updateBooking(booking.getId(), timeUpdate, "Shifted by 1h");
        entityManager.flush();
        entityManager.clear();

        bookingService.bookCarer(booking.getId(), carerId, "admin");
        entityManager.flush();
        entityManager.clear();

        bookingService.pulloutCarer(booking.getId(), carerId, "Carer ill", "carer");
        entityManager.flush();
        entityManager.clear();

        Booking reopened = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.OPEN, reopened.getStatus());
        assertNull(reopened.getAssignedCarerId());

        bookingService.bookCarer(booking.getId(), carerId, "admin");
        entityManager.flush();
        entityManager.clear();

        bookingService.completeBooking(booking.getId());
        entityManager.flush();
        entityManager.clear();

        Booking completed = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.COMPLETED, completed.getStatus());
        assertEquals(carerId, completed.getAssignedCarerId());

        // Separate BOOKED -> CANCELLED releases assignedCarerId under V2 constraints
        Booking toCancel = bookingService.createBooking(
                UUID.randomUUID(), "NIGHT",
                LocalDateTime.of(2027, 4, 2, 20, 0), LocalDateTime.of(2027, 4, 3, 8, 0),
                "RN", new BigDecimal("45.00"), "London", null, List.of("BLS"));
        bookingService.bookCarer(toCancel.getId(), carerId, "admin");
        bookingService.cancelBooking(toCancel.getId(), "Hospital cancelled shift", "hospital");
        entityManager.flush();
        entityManager.clear();

        Booking cancelled = bookingRepository.findById(toCancel.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getAssignedCarerId());
    }
}
