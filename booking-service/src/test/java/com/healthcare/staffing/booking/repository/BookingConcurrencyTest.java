package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.ShiftGates;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking_concurrency_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class BookingConcurrencyTest {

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
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void tearDown() {
        transactionTemplate.executeWithoutResult(status -> {
            idempotencyRecordRepository.deleteAll();
            bookingRepository.deleteAll();
        });
    }

    private BookingService bookingService(KafkaTemplate<String, Object> kafkaTemplate, String now) {
        Clock clock = Clock.fixed(Instant.parse(now), ZoneOffset.UTC);
        return new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate, clock,
                ShiftGates.real(bookingRepository, shiftRequestRepository, invitationLockRepository,
                        jpaEntityManager, clock));
    }

    @Test
    void competingBookCarerCallsAllowOnlyOneAssignmentAndEmitSingleEvent() throws Exception {
        UUID bookingId = createOpenBooking(new BigDecimal("35.00"));
        UUID carer1 = UUID.randomUUID();
        UUID carer2 = UUID.randomUUID();

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");

        RaceOutcome outcome = runConcurrentRace(
                bookingId,
                0L,
                "carer1",
                () -> bookingService.bookCarer(adminPrincipal("coordinator-1"), bookingId, carer1),
                "carer2",
                () -> bookingService.bookCarer(adminPrincipal("coordinator-2"), bookingId, carer2)
        );

        assertEquals(1, outcome.winners().size(), "Exactly one concurrent assignment must succeed");
        assertEquals(1, outcome.failures().size(), "Exactly one concurrent assignment must fail");
        assertOptimisticLockFailure(outcome.failures().get(0));

        Booking reloaded = bookingRepository.findById(bookingId).orElseThrow();
        UUID expectedWinnerCarer = outcome.winners().get(0).equals("carer1") ? carer1 : carer2;
        assertEquals(Booking.BookingStatus.BOOKED, reloaded.getStatus());
        assertEquals(expectedWinnerCarer, reloaded.getAssignedCarerId());
        assertEquals(1L, reloaded.getVersion());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(bookingId.toString()), eventCaptor.capture());
        BookingBooked event = assertInstanceOf(BookingBooked.class, eventCaptor.getValue());
        assertEquals(bookingId, event.getBookingId());
    }

    @Test
    void competingUpdateBookingAndBookCarerAllowsOnlyOneWinner() throws Exception {
        UUID bookingId = createOpenBooking(new BigDecimal("35.00"));
        UUID carerId = UUID.randomUUID();
        BookingUpdates rateUpdate = new BookingUpdates();
        rateUpdate.setHourlyRate(new BigDecimal("45.00"));

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");

        RaceOutcome outcome = runConcurrentRace(
                bookingId,
                0L,
                "bookCarer",
                () -> bookingService.bookCarer(adminPrincipal("coordinator"), bookingId, carerId),
                "updateBooking",
                () -> bookingService.updateBooking(adminPrincipal("coordinator"), bookingId, rateUpdate, "rate increase")
        );

        assertEquals(1, outcome.winners().size(), "Exactly one concurrent mutation must succeed");
        assertEquals(1, outcome.failures().size(), "Exactly one concurrent mutation must fail");
        assertOptimisticLockFailure(outcome.failures().get(0));

        Booking reloaded = bookingRepository.findById(bookingId).orElseThrow();
        assertEquals(1L, reloaded.getVersion());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(bookingId.toString()), eventCaptor.capture());

        if ("bookCarer".equals(outcome.winners().get(0))) {
            assertEquals(Booking.BookingStatus.BOOKED, reloaded.getStatus());
            assertEquals(carerId, reloaded.getAssignedCarerId());
            assertEquals(new BigDecimal("35.00"), reloaded.getHourlyRate());
            BookingBooked event = assertInstanceOf(BookingBooked.class, eventCaptor.getValue());
            assertEquals(bookingId, event.getBookingId());
        } else {
            assertEquals(Booking.BookingStatus.OPEN, reloaded.getStatus());
            assertNull(reloaded.getAssignedCarerId());
            assertEquals(new BigDecimal("45.00"), reloaded.getHourlyRate());
            BookingModified event = assertInstanceOf(BookingModified.class, eventCaptor.getValue());
            assertEquals(bookingId, event.getBookingId());
        }
    }

    @Test
    void competingCancelBookingAndCompleteBookingAllowsOnlyOneWinner() throws Exception {
        UUID bookingId = createOpenBooking(new BigDecimal("40.00"));
        UUID carerId = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> {
            Booking booking = bookingRepository.findById(bookingId).orElseThrow();
            booking.setAssignedCarerId(carerId);
            booking.setStatus(Booking.BookingStatus.BOOKED);
            bookingRepository.saveAndFlush(booking);
        });

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");

        RaceOutcome outcome = runConcurrentRace(
                bookingId,
                1L,
                "cancelBooking",
                () -> bookingService.cancelBooking(adminPrincipal("hospital"), bookingId, "Ward closed"),
                "completeBooking",
                () -> bookingService.completeBooking(adminPrincipal("hospital"), bookingId,
                        new com.healthcare.staffing.booking.dto.TimesheetEntry(
                                Instant.parse("2029-01-01T08:00:00Z"), Instant.parse("2029-01-01T16:00:00Z"), 30, null),
                        null)
        );

        assertEquals(1, outcome.winners().size(), "Exactly one terminal transition must succeed");
        assertEquals(1, outcome.failures().size(), "Exactly one terminal transition must fail");
        assertOptimisticLockFailure(outcome.failures().get(0));

        Booking reloaded = bookingRepository.findById(bookingId).orElseThrow();
        assertEquals(2L, reloaded.getVersion());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(bookingId.toString()), eventCaptor.capture());

        if ("cancelBooking".equals(outcome.winners().get(0))) {
            assertEquals(Booking.BookingStatus.CANCELLED, reloaded.getStatus());
            assertNull(reloaded.getAssignedCarerId());
            BookingCancelled event = assertInstanceOf(BookingCancelled.class, eventCaptor.getValue());
            assertEquals(bookingId, event.getBookingId());
            assertEquals(carerId, event.getPreviouslyAssignedCarerId());
        } else {
            assertEquals(Booking.BookingStatus.COMPLETED, reloaded.getStatus());
            assertEquals(carerId, reloaded.getAssignedCarerId());
            BookingCompleted event = assertInstanceOf(BookingCompleted.class, eventCaptor.getValue());
            assertEquals(bookingId, event.getBookingId());
            assertEquals(carerId, event.getAssignedCarerId());
        }
    }

    @Test
    void competingWorkedHoursAndPulloutNeverLeavesHoursOnAReleasedBooking() throws Exception {
        UUID bookingId = createOpenBooking(new BigDecimal("40.00"));
        UUID carerId = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> {
            Booking booking = bookingRepository.findById(bookingId).orElseThrow();
            booking.setAssignedCarerId(carerId);
            booking.setStatus(Booking.BookingStatus.BOOKED);
            bookingRepository.saveAndFlush(booking);
        });

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        BookingService bookingService = bookingService(kafkaTemplate, "2030-01-01T00:00:00Z");

        RaceOutcome outcome = runConcurrentRace(
                bookingId,
                1L,
                "submitWorkedHours",
                () -> bookingService.submitWorkedHours(adminPrincipal("hospital"), bookingId,
                        new com.healthcare.staffing.booking.dto.TimesheetEntry(
                                Instant.parse("2029-01-01T08:00:00Z"), Instant.parse("2029-01-01T16:00:00Z"), 30, null)),
                "pulloutCarer",
                () -> bookingService.pulloutCarer(adminPrincipal("hospital"), bookingId, carerId, "Unwell")
        );

        assertEquals(1, outcome.winners().size(), "Exactly one concurrent mutation must succeed");
        assertEquals(1, outcome.failures().size(), "Exactly one concurrent mutation must fail");
        assertOptimisticLockFailure(outcome.failures().get(0));

        Booking reloaded = bookingRepository.findById(bookingId).orElseThrow();
        if ("submitWorkedHours".equals(outcome.winners().get(0))) {
            assertEquals(Booking.BookingStatus.BOOKED, reloaded.getStatus());
            assertEquals(carerId, reloaded.getAssignedCarerId());
            assertEquals(com.healthcare.staffing.booking.domain.TimesheetStatus.SUBMITTED, reloaded.getTimesheetStatus());
            verifyNoInteractions(kafkaTemplate);
        } else {
            assertEquals(Booking.BookingStatus.OPEN, reloaded.getStatus());
            assertNull(reloaded.getAssignedCarerId());
            assertEquals(com.healthcare.staffing.booking.domain.TimesheetStatus.NONE, reloaded.getTimesheetStatus());
        }
    }

    private UUID createOpenBooking(BigDecimal hourlyRate) {
        return transactionTemplate.execute(status -> {
            Booking booking = new Booking(
                    ORG_ID,
                    UUID.randomUUID(),
                    "DAY",
                    Instant.parse("2027-06-01T08:00:00Z"),
                    Instant.parse("2027-06-01T16:00:00Z"),
                    "RN",
                    hourlyRate,
                    "London",
                    null,
                    List.of("BLS"),
                    "admin-setup"
            );
            return bookingRepository.saveAndFlush(booking).getId();
        });
    }

    private RaceOutcome runConcurrentRace(
            UUID bookingId,
            long expectedVersion,
            String name1,
            Runnable action1,
            String name2,
            Runnable action2) throws Exception {
        CountDownLatch bothLoaded = new CountDownLatch(2);
        List<String> winners = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> executeInsideSynchronizedTx(
                    bookingId, expectedVersion, bothLoaded, name1, action1, winners, failures));
            Future<?> second = executor.submit(() -> executeInsideSynchronizedTx(
                    bookingId, expectedVersion, bothLoaded, name2, action2, winners, failures));

            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        return new RaceOutcome(List.copyOf(winners), List.copyOf(failures));
    }

    private void executeInsideSynchronizedTx(
            UUID bookingId,
            long expectedVersion,
            CountDownLatch bothLoaded,
            String contenderName,
            Runnable action,
            List<String> winners,
            List<Throwable> failures) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Booking loaded = bookingRepository.findById(bookingId).orElseThrow();
                bothLoaded.countDown();
                try {
                    if (!bothLoaded.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent contender to load booking");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting at concurrency barrier", e);
                }
                assertEquals(expectedVersion, loaded.getVersion());
                action.run();
            });
            winners.add(contenderName);
        } catch (Throwable t) {
            failures.add(t);
        }
    }

    private static void assertOptimisticLockFailure(Throwable failure) {
        assertTrue(
                failure instanceof OptimisticLockingFailureException
                        || failure instanceof OptimisticLockException,
                () -> "Expected optimistic locking failure but got: " + failure);
    }

    private record RaceOutcome(List<String> winners, List<Throwable> failures) {
    }
}
