package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.InvitationLockRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import com.healthcare.staffing.booking.repository.ShiftSettingsRepository;
import com.healthcare.staffing.booking.service.BookingService;
import com.healthcare.staffing.booking.service.InvitationLockService;
import com.healthcare.staffing.booking.service.OpenMarkPublisher;
import com.healthcare.staffing.booking.service.ShiftGate;
import com.healthcare.staffing.booking.service.ShiftRequestService;
import com.healthcare.staffing.booking.service.ShiftRequestUpkeep;
import com.healthcare.staffing.booking.service.ShiftSettingsService;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * The real services, each call in its own transaction, on the real migrations. Only Kafka and the
 * clock are replaced. Set TEST_BOOKING_DB_URL (and _USERNAME, _PASSWORD) to run on PostgreSQL instead
 * of H2. The tests DELETE EVERYTHING in that database, so it must be a throwaway one on this computer
 * whose name ends in {@code _test}.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "sanitas.shift-requests.enabled=true"
})
@Import({BookingService.class, ShiftGate.class, ShiftRequestService.class, InvitationLockService.class,
        ShiftSettingsService.class, OpenMarkPublisher.class, ShiftRequestUpkeep.class,
        ShiftRequestTestBase.Config.class})
abstract class ShiftRequestTestBase {

    static final UUID ORG = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID OTHER_ORG = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID HOME = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    static final UUID OTHER_HOME = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    static final Instant NOW = Instant.parse("2027-03-01T08:00:00Z");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String url = System.getenv("TEST_BOOKING_DB_URL");
        if (url != null && !url.matches("jdbc:postgresql://(localhost|127\\.0\\.0\\.1)(:\\d+)?/\\w+_test(\\?.*)?")) {
            throw new IllegalStateException("TEST_BOOKING_DB_URL must name a local database ending in _test: "
                    + "these tests delete everything in it");
        }
        registry.add("spring.datasource.url", () -> url != null ? url
                : "jdbc:h2:mem:shift_requests_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.driver-class-name",
                () -> url != null ? "org.postgresql.Driver" : "org.h2.Driver");
        registry.add("spring.datasource.username", () -> url != null ? System.getenv("TEST_BOOKING_DB_USERNAME") : "sa");
        registry.add("spring.datasource.password", () -> url != null ? System.getenv("TEST_BOOKING_DB_PASSWORD") : "");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 12);
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }

        /** On another thread, as in the real service, but waits for it so that a test can look at the result. */
        @Bean
        Executor openMarkExecutor() {
            return task -> CompletableFuture.runAsync(task).join();
        }
    }

    static class MovableClock extends Clock {
        volatile Instant now = NOW;

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @Autowired MovableClock clock;
    @Autowired BookingService bookingService;
    @Autowired ShiftRequestService requestService;
    @Autowired InvitationLockService lockService;
    @Autowired ShiftSettingsService settingsService;
    @Autowired ShiftRequestUpkeep upkeep;
    @Autowired BookingRepository bookings;
    @Autowired BookingIdempotencyRecordRepository idempotencyRecords;
    @Autowired ShiftRequestRepository requests;
    @Autowired InvitationLockRepository locks;
    @Autowired ShiftSettingsRepository settings;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean KafkaTemplate<String, Object> kafka;

    final List<Object> events = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void setUpKafkaAndClock() {
        clock.now = NOW;
        kafkaWorks();
    }

    @AfterEach
    void deleteEverything() {
        idempotencyRecords.deleteAll();
        locks.deleteAll();
        requests.deleteAll();
        settings.deleteAll();
        bookings.deleteAll();
        jdbc.update("DELETE FROM shift_request_carers");
    }

    void kafkaWorks() {
        doAnswer(call -> {
            events.add(call.getArgument(2));
            return CompletableFuture.completedFuture(null);
        }).when(kafka).send(anyString(), anyString(), any());
    }

    void kafkaFails() {
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("Kafka is down")))
                .when(kafka).send(anyString(), anyString(), any());
    }

    void later(Duration time) {
        clock.now = clock.now.plus(time);
    }

    // People and services

    static SanitasPrincipal principal(String subject, String role, UUID organisationId, UUID carerId, UUID... homes) {
        Jwt.Builder jwt = jwt(subject).claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, organisationId.toString());
        if (carerId != null) {
            jwt.claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString());
        }
        if (homes.length > 0) {
            jwt.claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, Arrays.stream(homes).map(UUID::toString).toList());
        }
        return SanitasPrincipal.fromJwt(jwt.build());
    }

    private static SanitasPrincipal service(String name, String scope) {
        return SanitasPrincipal.fromJwt(jwt(name).claim(SanitasJwtClaims.CLAIM_CLIENT_ID, name)
                .claim(SanitasJwtClaims.CLAIM_SCOPE, scope).build());
    }

    private static Jwt.Builder jwt(String subject) {
        return Jwt.withTokenValue("tok").header("alg", "RS256").subject(subject)
                .issuedAt(NOW).expiresAt(NOW.plusSeconds(300));
    }

    static SanitasPrincipal carer(UUID carerId) {
        return principal("carer-" + carerId, SanitasJwtClaims.ROLE_CARER, ORG, carerId);
    }

    static final SanitasPrincipal ADMIN = principal("admin", SanitasJwtClaims.ROLE_ORG_ADMIN, ORG, null);
    static final SanitasPrincipal MANAGER = principal("manager", SanitasJwtClaims.ROLE_FACILITY_MANAGER, ORG, null, HOME);
    static final SanitasPrincipal OTHER_HOMES_MANAGER =
            principal("other-manager", SanitasJwtClaims.ROLE_FACILITY_MANAGER, ORG, null, OTHER_HOME);
    static final SanitasPrincipal REPAIR_JOB =
            service("booking-orchestration-reconciler", SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE);
    static final SanitasPrincipal INVITATION_SERVICE =
            service("invitation-service", SanitasJwtClaims.SCOPE_INTERNAL_INVITATION_LOCK);

    // Short names for what the orchestrator and the managers do

    /** A shift in three days, at a home that uses the default settings. */
    UUID shift() {
        return shift(NOW.plus(Duration.ofDays(3)));
    }

    UUID shift(Instant start) {
        return bookings.saveAndFlush(new Booking(ORG, HOME, "DAY", start, start.plus(Duration.ofHours(8)), "RN",
                new BigDecimal("20.00"), "London", null, new ArrayList<>(List.of("BLS")), "admin")).getId();
    }

    void homeUses(ShiftSettings.Way way) {
        UpdateShiftSettingsRequest update = new UpdateShiftSettingsRequest();
        update.setWay(way);
        update.setVersion(settingsService.get(MANAGER, HOME).version());
        settingsService.update(MANAGER, HOME, update);
    }

    void carersMayWaitFor(int shifts) {
        UpdateShiftSettingsRequest update = new UpdateShiftSettingsRequest();
        update.setMaxWaitingPerCarer(shifts);
        update.setVersion(settingsService.get(ADMIN, null).version());
        settingsService.update(ADMIN, null, update);
    }

    ShiftRequestTicket ask(UUID bookingId, UUID carerId) {
        return requestService.create(carer(carerId), bookingId, carerId, booking(bookingId).getTermsVersion(), null);
    }

    /** The whole take: asked, time blocked, held. */
    ShiftRequestTicket hold(UUID bookingId, UUID carerId) {
        ShiftRequestTicket asked = ask(bookingId, carerId);
        return requestService.reserve(carer(carerId), asked.id(), asked.attempt());
    }

    void invite(UUID invitationId, UUID bookingId, UUID carerId, boolean declineWaiting) {
        lockService.lock(MANAGER, invitationId, bookingId, carerId, clock.now.plus(Duration.ofHours(24)),
                booking(bookingId).getTermsVersion(), declineWaiting);
    }

    void change(UUID bookingId, java.util.function.Consumer<BookingUpdates> change) {
        BookingUpdates updates = new BookingUpdates();
        change.accept(updates);
        bookingService.updateBooking(MANAGER, bookingId, updates, null);
    }

    Booking booking(UUID bookingId) {
        return bookings.findById(bookingId).orElseThrow();
    }

    ShiftRequest request(ShiftRequestTicket ticket) {
        return requests.findById(ticket.id()).orElseThrow();
    }

    /** The open marks sent so far, in order. */
    List<Boolean> openMarks() {
        return events.stream().filter(BookingOpenToCarersChanged.class::isInstance)
                .map(event -> ((BookingOpenToCarersChanged) event).isOpenToCarers()).toList();
    }

    static void assertRefused(String reasonCode, Executable command) {
        assertEquals(reasonCode, assertThrows(DomainConflictException.class, command).getReasonCode());
    }
}
