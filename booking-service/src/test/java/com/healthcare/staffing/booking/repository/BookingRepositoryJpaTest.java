package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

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

    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static SanitasPrincipal adminPrincipal(String sub) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private BookingIdempotencyRecordRepository idempotencyRecordRepository;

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
        BookingService bookingService = new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = adminPrincipal("admin-sub-1");
        Booking created = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 3, 2, 8, 0), LocalDateTime.of(2027, 3, 2, 16, 0),
                "RN", new BigDecimal("40.00"), "London", null, List.of("BLS", "ACLS"));
        entityManager.flush();
        entityManager.clear();

        BookingUpdates firstUpdate = new BookingUpdates();
        firstUpdate.setRequiredQualifications(List.of("BLS", "ICU"));
        bookingService.updateBooking(admin, created.getId(), firstUpdate, "first change");
        entityManager.flush();
        entityManager.clear();

        BookingUpdates secondUpdate = new BookingUpdates();
        secondUpdate.setRequiredQualifications(List.of("FIRST_AID"));
        bookingService.updateBooking(admin, created.getId(), secondUpdate, "second change");
        entityManager.flush();
        entityManager.clear();

        Booking reloaded = bookingRepository.findById(created.getId()).orElseThrow();
        assertEquals(List.of("FIRST_AID"), reloaded.getRequiredQualifications());
        assertEquals(ORG_ID, reloaded.getOrganisationId());
        assertEquals("admin-sub-1", reloaded.getCreatedBy());
        assertEquals("admin-sub-1", reloaded.getUpdatedBy());
    }

    @Test
    void persistsFullBookingStateMachineLifecycleUnderFlywayConstraints() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = adminPrincipal("admin-sub-lifecycle");
        UUID carerId = UUID.randomUUID();

        // OPEN -> update times -> BOOKED -> pullout (OPEN) -> BOOKED -> COMPLETED
        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 4, 1, 8, 0), LocalDateTime.of(2027, 4, 1, 16, 0),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        entityManager.flush();
        entityManager.clear();

        BookingUpdates timeUpdate = new BookingUpdates();
        timeUpdate.setStartTime(LocalDateTime.of(2027, 4, 1, 9, 0));
        timeUpdate.setEndTime(LocalDateTime.of(2027, 4, 1, 17, 0));
        bookingService.updateBooking(admin, booking.getId(), timeUpdate, "Shifted by 1h");
        entityManager.flush();
        entityManager.clear();

        bookingService.bookCarer(admin, booking.getId(), carerId);
        entityManager.flush();
        entityManager.clear();

        bookingService.pulloutCarer(admin, booking.getId(), carerId, "Carer ill");
        entityManager.flush();
        entityManager.clear();

        Booking reopened = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.OPEN, reopened.getStatus());
        assertNull(reopened.getAssignedCarerId());
        assertNull(reopened.getBookedBy());

        bookingService.bookCarer(admin, booking.getId(), carerId);
        entityManager.flush();
        entityManager.clear();

        bookingService.completeBooking(admin, booking.getId());
        entityManager.flush();
        entityManager.clear();

        Booking completed = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.COMPLETED, completed.getStatus());
        assertEquals(carerId, completed.getAssignedCarerId());
        assertEquals("admin-sub-lifecycle", completed.getCompletedBy());

        // Separate BOOKED -> CANCELLED releases assignedCarerId under V2 constraints
        Booking toCancel = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "NIGHT",
                LocalDateTime.of(2027, 4, 2, 20, 0), LocalDateTime.of(2027, 4, 3, 8, 0),
                "RN", new BigDecimal("45.00"), "London", null, List.of("BLS"));
        bookingService.bookCarer(admin, toCancel.getId(), carerId);
        bookingService.cancelBooking(admin, toCancel.getId(), "Hospital cancelled shift");
        entityManager.flush();
        entityManager.clear();

        Booking cancelled = bookingRepository.findById(toCancel.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getAssignedCarerId());
        assertNull(cancelled.getAssignmentToken());
        assertEquals("admin-sub-lifecycle", cancelled.getCancelledBy());
    }

    @Test
    void bookCarerIdempotencyReplaysWithoutVersionBumpOrDuplicateEventAndRejectsParameterMismatch() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = adminPrincipal("admin-sub-idem");
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();

        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 4, 5, 8, 0), LocalDateTime.of(2027, 4, 5, 16, 0),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        Booking otherBooking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "NIGHT",
                LocalDateTime.of(2027, 4, 6, 20, 0), LocalDateTime.of(2027, 4, 7, 8, 0),
                "RN", new BigDecimal("45.00"), "London", null, List.of("BLS"));
        entityManager.flush();
        entityManager.clear();

        bookingService.bookCarer(admin, booking.getId(), carerId, "saga-book-1");
        entityManager.flush();
        entityManager.clear();

        Booking booked = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.BOOKED, booked.getStatus());
        assertEquals(carerId, booked.getAssignedCarerId());
        assertEquals("saga-book-1", booked.getAssignmentToken());
        assertEquals("admin-sub-idem", booked.getBookedBy());
        assertEquals(1L, booked.getVersion());

        BookingIdempotencyRecord record = idempotencyRecordRepository.findById("saga-book-1").orElseThrow();
        assertEquals("BOOK", record.getOperation());
        assertEquals(booking.getId(), record.getBookingId());
        assertEquals(carerId, record.getCarerId());
        assertFalse(record.isNew());

        // Idempotent replay: succeeds with no DB mutation and no duplicate Kafka event
        bookingService.bookCarer(admin, booking.getId(), carerId, "saga-book-1");
        entityManager.flush();
        entityManager.clear();

        Booking afterReplay = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(1L, afterReplay.getVersion());
        assertEquals("saga-book-1", afterReplay.getAssignmentToken());
        verify(kafkaTemplate, times(1))
                .send(eq("booking-events"), eq(booking.getId().toString()), any(BookingBooked.class));

        // Reusing the same key for a different carer or booking is rejected with 409 Conflict
        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(admin, booking.getId(), otherCarerId, "saga-book-1"));
        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(admin, otherBooking.getId(), carerId, "saga-book-1"));
    }

    @Test
    void pulloutCarerSupportsIdempotentReplayAndRejectsStaleTokenEvenForSameCarer() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = adminPrincipal("admin-sub-pullout");
        UUID carerId = UUID.randomUUID();

        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 4, 8, 8, 0), LocalDateTime.of(2027, 4, 8, 16, 0),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        entityManager.flush();
        entityManager.clear();

        // First assignment under token-1
        bookingService.bookCarer(admin, booking.getId(), carerId, "saga-1:book");
        entityManager.flush();
        entityManager.clear();

        // Matching tokenized pullout succeeds and clears assignment token
        bookingService.pulloutCarer(
                admin, booking.getId(), carerId, "Compensation", "saga-1:pullout", "saga-1:book");
        entityManager.flush();
        entityManager.clear();

        Booking reopened = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.OPEN, reopened.getStatus());
        assertNull(reopened.getAssignedCarerId());
        assertNull(reopened.getAssignmentToken());
        assertEquals(2L, reopened.getVersion());

        // Replay of the same pullout key returns cleanly without a second event or version bump
        bookingService.pulloutCarer(
                admin, booking.getId(), carerId, "Compensation", "saga-1:pullout", "saga-1:book");
        entityManager.flush();
        entityManager.clear();
        assertEquals(2L, bookingRepository.findById(booking.getId()).orElseThrow().getVersion());
        verify(kafkaTemplate, times(1))
                .send(eq("booking-events"), eq(booking.getId().toString()), any(BookingPullout.class));

        // Replaying the original book key after pullout acts as a replay of the previously accepted
        // operation (no mutation back to BOOKED and no duplicate BookingBooked event)
        bookingService.bookCarer(admin, booking.getId(), carerId, "saga-1:book");
        entityManager.flush();
        entityManager.clear();
        Booking stillOpenAfterBookReplay = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.OPEN, stillOpenAfterBookReplay.getStatus());
        assertEquals(2L, stillOpenAfterBookReplay.getVersion());
        verify(kafkaTemplate, times(1))
                .send(eq("booking-events"), eq(booking.getId().toString()), any(BookingBooked.class));

        // Reassign the SAME carer under a NEW assignment token (saga-2:book)
        bookingService.bookCarer(admin, booking.getId(), carerId, "saga-2:book");
        entityManager.flush();
        entityManager.clear();

        Booking rebooked = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.BOOKED, rebooked.getStatus());
        assertEquals(carerId, rebooked.getAssignedCarerId());
        assertEquals("saga-2:book", rebooked.getAssignmentToken());
        assertEquals(3L, rebooked.getVersion());

        // Stale compensation carrying saga-1:book must NOT undo the newer saga-2:book assignment
        assertThrows(DomainConflictException.class, () -> bookingService.pulloutCarer(
                admin, booking.getId(), carerId, "Stale compensation", "saga-1:stale-comp", "saga-1:book"));

        Booking stillBooked = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.BOOKED, stillBooked.getStatus());
        assertEquals(carerId, stillBooked.getAssignedCarerId());
        assertEquals("saga-2:book", stillBooked.getAssignmentToken());
        assertEquals(3L, stillBooked.getVersion());
        verify(kafkaTemplate, times(1))
                .send(eq("booking-events"), eq(booking.getId().toString()), any(BookingPullout.class));

        // Cancelling a booked shift also clears assignmentToken
        bookingService.cancelBooking(admin, booking.getId(), "Ward closed");
        entityManager.flush();
        entityManager.clear();

        Booking cancelled = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getAssignedCarerId());
        assertNull(cancelled.getAssignmentToken());
    }
}
