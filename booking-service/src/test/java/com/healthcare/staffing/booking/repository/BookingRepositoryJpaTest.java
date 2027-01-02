package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.ShiftGates;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.booking.domain.TimesheetStatus;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.TimesheetEntry;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.persistence.EntityManager;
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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
    private ShiftRequestRepository shiftRequestRepository;

    @Autowired
    private InvitationLockRepository invitationLockRepository;

    @Autowired
    private EntityManager jpaEntityManager;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private BookingIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private TestEntityManager entityManager;

    private BookingService bookingService(KafkaTemplate<String, Object> kafkaTemplate, String now) {
        Clock clock = Clock.fixed(Instant.parse(now), ZoneOffset.UTC);
        return new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate, clock,
                ShiftGates.real(bookingRepository, shiftRequestRepository, invitationLockRepository,
                        jpaEntityManager, clock));
    }

    @Autowired
    private javax.sql.DataSource dataSource;

    /** The tests use their own database address, like a deployment does. */
    @Test
    void anotherDatabaseAddressKeepsTheTimeLimits() {
        assertEquals("-c lock_timeout=3000 -c statement_timeout=4000",
                ((com.zaxxer.hikari.HikariDataSource) dataSource).getDataSourceProperties().get("options"));
    }

    @Test
    void persistsAndReloadsBookingFromDatabaseUnderHibernate7AndSpringBoot4() {
        UUID facilityId = UUID.randomUUID();
        Instant start= Instant.parse("2027-03-01T08:00:00Z");
        Instant end= Instant.parse("2027-03-01T20:00:00Z");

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
                Instant.parse("2027-03-05T08:00:00Z"), Instant.parse("2027-03-05T16:00:00Z"),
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
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");

        SanitasPrincipal admin = adminPrincipal("admin-sub-1");
        Booking created = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                Instant.parse("2027-03-02T08:00:00Z"), Instant.parse("2027-03-02T16:00:00Z"),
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
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");
        SanitasPrincipal admin = adminPrincipal("admin-sub-lifecycle");
        UUID carerId = UUID.randomUUID();

        // OPEN -> update times -> BOOKED -> pullout (OPEN) -> BOOKED -> COMPLETED
        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                Instant.parse("2027-04-01T08:00:00Z"), Instant.parse("2027-04-01T16:00:00Z"),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        entityManager.flush();
        entityManager.clear();

        BookingUpdates timeUpdate = new BookingUpdates();
        timeUpdate.setStartTime(Instant.parse("2027-04-01T09:00:00Z"));
        timeUpdate.setEndTime(Instant.parse("2027-04-01T17:00:00Z"));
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

        bookingService.completeBooking(admin, booking.getId(),
                new com.healthcare.staffing.booking.dto.TimesheetEntry(
                        booking.getStartTime(), booking.getEndTime(), 30, null), null);
        entityManager.flush();
        entityManager.clear();

        Booking completed = bookingRepository.findById(booking.getId()).orElseThrow();
        assertEquals(Booking.BookingStatus.COMPLETED, completed.getStatus());
        assertEquals(carerId, completed.getAssignedCarerId());
        assertEquals("admin-sub-lifecycle", completed.getCompletedBy());

        // Separate BOOKED -> CANCELLED releases assignedCarerId under V2 constraints
        Booking toCancel = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "NIGHT",
                Instant.parse("2027-04-02T20:00:00Z"), Instant.parse("2027-04-03T08:00:00Z"),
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
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");
        SanitasPrincipal admin = adminPrincipal("admin-sub-idem");
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();

        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                Instant.parse("2027-04-05T08:00:00Z"), Instant.parse("2027-04-05T16:00:00Z"),
                "RN", new BigDecimal("42.00"), "London", null, List.of("BLS"));
        Booking otherBooking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "NIGHT",
                Instant.parse("2027-04-06T20:00:00Z"), Instant.parse("2027-04-07T08:00:00Z"),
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
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");
        SanitasPrincipal admin = adminPrincipal("admin-sub-pullout");
        UUID carerId = UUID.randomUUID();

        Booking booking = bookingService.createBooking(
                admin, null, UUID.randomUUID(), "DAY",
                Instant.parse("2027-04-08T08:00:00Z"), Instant.parse("2027-04-08T16:00:00Z"),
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

    @Test
    void listFiltersNarrowResultsWithoutWideningTheCallersScope() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");
        UUID facilityA = UUID.randomUUID();
        UUID facilityB = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();

        UUID open = persistBooking(ORG_ID, facilityA, null);
        UUID mine = persistBooking(ORG_ID, facilityA, me);
        UUID theirs = persistBooking(ORG_ID, facilityB, colleague);
        UUID otherOrg = persistBooking(UUID.randomUUID(), facilityA, me);

        SanitasPrincipal admin = adminPrincipal("admin");
        SanitasPrincipal managerA = principal("fm", SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(facilityA.toString()));
        SanitasPrincipal carer = principal("carer", SanitasJwtClaims.ROLE_CARER,
                SanitasJwtClaims.CLAIM_CARER_ID, me.toString());

        assertEquals(Set.of(open, mine, theirs), ids(bookingService.getBookings(admin, null, false, null, 0, 20)));
        assertEquals(Set.of(open, mine), ids(bookingService.getBookings(managerA, null, false, null, 0, 20)));
        assertEquals(Set.of(open, mine), ids(bookingService.getBookings(carer, null, false, null, 0, 20)));
        assertEquals(Set.of(mine), ids(bookingService.getBookings(carer, null, true, null, 0, 20)));
        assertEquals(Set.of(open),
                ids(bookingService.getBookings(carer, Booking.BookingStatus.OPEN, false, null, 0, 20)));
        assertEquals(Set.of(theirs), ids(bookingService.getBookings(admin, null, false, colleague, 0, 20)));
        assertEquals(Set.of(), ids(bookingService.getBookings(managerA, null, false, colleague, 0, 20)));
        assertEquals(Set.of(mine),
                ids(bookingService.getBookings(admin, Booking.BookingStatus.BOOKED, false, me, 0, 20)));
        assertFalse(ids(bookingService.getBookings(admin, null, false, me, 0, 20)).contains(otherOrg));

        assertThrows(DomainForbiddenException.class,
                () -> bookingService.getBookings(carer, null, false, colleague, 0, 20));
        assertThrows(DomainValidationException.class,
                () -> bookingService.getBookings(admin, null, true, null, 0, 20));
    }

    @Test
    void workedHoursSurviveAReloadAndUnchangedCompletionNeedsNoReason() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");
        UUID id = persistBooking(ORG_ID, UUID.randomUUID(), UUID.randomUUID());
        SanitasPrincipal admin = adminPrincipal("admin");
        // Sub-microsecond input must not look like a change once it has been through the database
        TimesheetEntry worked = new TimesheetEntry(Instant.parse("2027-04-01T08:00:00.123456789Z"),
                Instant.parse("2027-04-01T16:00:00.987654321Z"), 30, "Synthetic note");

        bookingService.submitWorkedHours(admin, id, worked);
        entityManager.clear();
        bookingService.completeBooking(admin, id, worked, null);
        entityManager.clear();

        Booking reloaded = bookingRepository.findById(id).orElseThrow();
        assertEquals(TimesheetStatus.CONFIRMED, reloaded.getTimesheetStatus());
        assertEquals(new BigDecimal("7.50"), reloaded.getWorkedHours());
        assertEquals("Synthetic note", reloaded.getTimesheetNotes());
        assertNull(reloaded.getTimesheetAdjustmentReason());
    }

    private UUID persistBooking(UUID organisationId, UUID facilityId, UUID carerId) {
        Booking booking = new Booking(organisationId, facilityId, "DAY",
                Instant.parse("2027-04-01T08:00:00Z"), Instant.parse("2027-04-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "creator");
        if (carerId != null) {
            booking.setAssignedCarerId(carerId);
            booking.setStatus(Booking.BookingStatus.BOOKED);
        }
        UUID id = bookingRepository.saveAndFlush(booking).getId();
        entityManager.clear();
        return id;
    }

    private static Set<UUID> ids(PageResponse<BookingResponse> page) {
        return page.content().stream().map(BookingResponse::id).collect(Collectors.toSet());
    }

    private static SanitasPrincipal principal(String sub, String role, String claim, Object value) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_ID.toString())
                .claim(claim, value)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }
}
