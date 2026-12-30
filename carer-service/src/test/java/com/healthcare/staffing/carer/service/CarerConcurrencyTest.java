package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerIdempotencyRecordRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:carer_concurrency_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CarerConcurrencyTest {

    @Autowired
    private CarerRepository carerRepository;

    @Autowired
    private CarerAvailabilityBlockRepository availabilityBlockRepository;

    @Autowired
    private CarerIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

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

    private CarerService newCarerService() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        return new CarerService(carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);
    }

    private Carer createCommittedCarer(CarerService carerService, TransactionTemplate txTemplate, String prefix) {
        return txTemplate.execute(status -> carerService.createCarer(
                adminPrincipal("admin-setup"), null,
                "Synthetic", "Concurrent",
                prefix + "." + UUID.randomUUID() + "@example.test",
                "+440000000099", "London", "RN", List.of("BLS"), "CITIZEN", 40));
    }

    @Test
    void concurrentOverlappingAvailabilityBlocksAllowOnlyOne() throws Exception {
        CarerService carerService = newCarerService();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Carer carer = createCommittedCarer(carerService, txTemplate, "overlap");
        assertNotNull(carer);

        CountDownLatch firstAcquiredLock = new CountDownLatch(1);
        CountDownLatch secondEnteredTx = new CountDownLatch(1);
        CountDownLatch allowFirstCommit = new CountDownLatch(1);
        AtomicReference<Thread> secondThread = new AtomicReference<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> firstFuture = executor.submit(() -> txTemplate.executeWithoutResult(status -> {
                carerService.blockAvailability(
                        adminPrincipal("synthetic-orchestrator-1"),
                        carer.getId(),
                        Instant.parse("2027-08-01T08:00:00Z"),
                        Instant.parse("2027-08-01T16:00:00Z"),
                        UUID.randomUUID());
                firstAcquiredLock.countDown();
                awaitLatch(allowFirstCommit, "allowFirstCommit");
            }));

            Future<DomainConflictException> secondFuture = executor.submit(() -> {
                secondThread.set(Thread.currentThread());
                awaitLatch(firstAcquiredLock, "firstAcquiredLock");
                return assertThrows(DomainConflictException.class, () ->
                        txTemplate.executeWithoutResult(status -> {
                            secondEnteredTx.countDown();
                            carerService.blockAvailability(
                                    adminPrincipal("synthetic-orchestrator-2"),
                                    carer.getId(),
                                    Instant.parse("2027-08-01T12:00:00Z"),
                                    Instant.parse("2027-08-01T20:00:00Z"),
                                    UUID.randomUUID());
                        }));
            });

            assertTrue(secondEnteredTx.await(5, TimeUnit.SECONDS));
            waitUntilContendingThreadBlocksOnLock(secondThread.get(), secondFuture);
            assertFalse(secondFuture.isDone(), "Second transaction must block on FOR UPDATE row lock until first commits");

            allowFirstCommit.countDown();

            firstFuture.get(10, TimeUnit.SECONDS);
            DomainConflictException conflict = secondFuture.get(10, TimeUnit.SECONDS);
            assertTrue(conflict.getMessage().contains("overlapping"));
        } finally {
            allowFirstCommit.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(1, availabilityBlockRepository.findByCarerId(carer.getId()).size());
    }

    @Test
    void concurrentBackToBackNonOverlappingBlocksBothSucceed() throws Exception {
        CarerService carerService = newCarerService();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Carer carer = createCommittedCarer(carerService, txTemplate, "adjacent");
        assertNotNull(carer);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        CopyOnWriteArrayList<Throwable> unexpected = new CopyOnWriteArrayList<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Runnable morningShift = () -> {
                ready.countDown();
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                            adminPrincipal("synthetic-orchestrator-1"),
                            carer.getId(),
                            Instant.parse("2027-08-02T08:00:00Z"),
                            Instant.parse("2027-08-02T16:00:00Z"),
                            UUID.randomUUID()));
                    successes.incrementAndGet();
                } catch (Throwable t) {
                    unexpected.add(t);
                }
            };

            Runnable eveningShift = () -> {
                ready.countDown();
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                            adminPrincipal("synthetic-orchestrator-2"),
                            carer.getId(),
                            Instant.parse("2027-08-02T16:00:00Z"),
                            Instant.parse("2027-08-02T22:00:00Z"),
                            UUID.randomUUID()));
                    successes.incrementAndGet();
                } catch (Throwable t) {
                    unexpected.add(t);
                }
            };

            Future<?> f1 = executor.submit(morningShift);
            Future<?> f2 = executor.submit(eveningShift);

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertTrue(unexpected.isEmpty(), () -> "Unexpected errors: " + unexpected);
        assertEquals(2, successes.get(), "Both back-to-back shifts must succeed under half-open semantics");
        assertEquals(2, availabilityBlockRepository.findByCarerId(carer.getId()).size());
    }

    @Test
    void concurrentSuspensionAndBlockAvailabilitySerializeWithoutInconsistentState() throws Exception {
        CarerService carerService = newCarerService();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Carer carer = createCommittedCarer(carerService, txTemplate, "suspend");
        assertNotNull(carer);

        CountDownLatch suspensionLockedRow = new CountDownLatch(1);
        CountDownLatch blockEnteredTx = new CountDownLatch(1);
        CountDownLatch allowSuspensionCommit = new CountDownLatch(1);
        AtomicReference<Thread> blockThread = new AtomicReference<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> suspendFuture = executor.submit(() -> txTemplate.executeWithoutResult(status -> {
                carerService.updateCarerStatus(adminPrincipal("admin-suspend"), carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance hold");
                suspensionLockedRow.countDown();
                awaitLatch(allowSuspensionCommit, "allowSuspensionCommit");
            }));

            Future<DomainConflictException> blockFuture = executor.submit(() -> {
                blockThread.set(Thread.currentThread());
                awaitLatch(suspensionLockedRow, "suspensionLockedRow");
                return assertThrows(DomainConflictException.class, () ->
                        txTemplate.executeWithoutResult(status -> {
                            blockEnteredTx.countDown();
                            carerService.blockAvailability(
                                    adminPrincipal("synthetic-orchestrator"),
                                    carer.getId(),
                                    Instant.parse("2027-08-03T08:00:00Z"),
                                    Instant.parse("2027-08-03T16:00:00Z"),
                                    UUID.randomUUID());
                        }));
            });

            assertTrue(blockEnteredTx.await(5, TimeUnit.SECONDS));
            waitUntilContendingThreadBlocksOnLock(blockThread.get(), blockFuture);
            assertFalse(blockFuture.isDone(), "blockAvailability must block on FOR UPDATE row lock until suspension commits");

            allowSuspensionCommit.countDown();

            suspendFuture.get(10, TimeUnit.SECONDS);
            DomainConflictException conflict = blockFuture.get(10, TimeUnit.SECONDS);
            assertTrue(conflict.getMessage().contains("not active"));
        } finally {
            allowSuspensionCommit.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        Carer reloaded = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(Carer.CarerStatus.SUSPENDED, reloaded.getStatus());
        assertTrue(availabilityBlockRepository.findByCarerId(carer.getId()).isEmpty(),
                "No availability block may commit after suspension");
    }

    @Test
    void concurrentIdenticalBlockRetriesWithSameIdempotencyKeyBothSucceed() throws Exception {
        CarerService carerService = newCarerService();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Carer carer = createCommittedCarer(carerService, txTemplate, "idem-retry");
        assertNotNull(carer);

        UUID bookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-08-04T08:00:00Z");
        Instant end= Instant.parse("2027-08-04T16:00:00Z");
        String idempotencyKey = "idem-concurrent-block-" + UUID.randomUUID();

        CountDownLatch firstAcquiredLock = new CountDownLatch(1);
        CountDownLatch secondEnteredTx = new CountDownLatch(1);
        CountDownLatch allowFirstCommit = new CountDownLatch(1);
        AtomicReference<Thread> secondThread = new AtomicReference<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> firstFuture = executor.submit(() -> txTemplate.executeWithoutResult(status -> {
                carerService.blockAvailability(adminPrincipal("synthetic-orchestrator"), carer.getId(), start, end, bookingId,
                        idempotencyKey);
                firstAcquiredLock.countDown();
                awaitLatch(allowFirstCommit, "allowFirstCommit");
            }));

            Future<?> secondFuture = executor.submit(() -> {
                secondThread.set(Thread.currentThread());
                awaitLatch(firstAcquiredLock, "firstAcquiredLock");
                txTemplate.executeWithoutResult(status -> {
                    secondEnteredTx.countDown();
                    carerService.blockAvailability(adminPrincipal("synthetic-orchestrator"), carer.getId(), start, end, bookingId,
                            idempotencyKey);
                });
            });

            assertTrue(secondEnteredTx.await(5, TimeUnit.SECONDS));
            waitUntilContendingThreadBlocksOnLock(secondThread.get(), secondFuture);
            assertFalse(secondFuture.isDone(), "Second retry must block on FOR UPDATE row lock until first commits");

            allowFirstCommit.countDown();

            firstFuture.get(10, TimeUnit.SECONDS);
            secondFuture.get(10, TimeUnit.SECONDS);
        } finally {
            allowFirstCommit.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(1, availabilityBlockRepository.findByCarerId(carer.getId()).size());
        assertTrue(idempotencyRecordRepository.findById(idempotencyKey).isPresent());
    }

    @Test
    void lateReleasesRacingWithANewReservationNeverRemoveItsBlock() throws Exception {
        CarerService carerService = newCarerService();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        UUID carerId = createCommittedCarer(carerService, txTemplate, "token-race").getId();
        SanitasPrincipal caller = adminPrincipal("synthetic-orchestrator");
        int rounds = 50;

        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            for (int round = 0; round < rounds; round++) {
                UUID bookingId = UUID.randomUUID();
                Instant start = Instant.parse("2027-08-10T08:00:00Z").plus(java.time.Duration.ofDays(round));
                Instant end = start.plus(java.time.Duration.ofHours(8));
                CyclicBarrier together = new CyclicBarrier(3);

                // Two copies of the clean-up for an earlier reservation that never got its block
                Callable<Void> lateRelease = () -> {
                    together.await(5, TimeUnit.SECONDS);
                    assertThrows(ResourceNotFoundException.class, () -> txTemplate.executeWithoutResult(status ->
                            carerService.unblockAvailability(
                                    caller, carerId, bookingId, bookingId + ":1:unblock", bookingId + ":1")));
                    return null;
                };
                Callable<Void> newReservation = () -> {
                    together.await(5, TimeUnit.SECONDS);
                    txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                            caller, carerId, start, end, bookingId, bookingId + ":2:block", bookingId + ":2"));
                    return null;
                };
                List<Future<Void>> results = List.of(
                        executor.submit(lateRelease), executor.submit(newReservation), executor.submit(lateRelease));
                for (Future<Void> result : results) {
                    result.get(10, TimeUnit.SECONDS);
                }
                assertEquals(bookingId + ":2",
                        availabilityBlockRepository.findByCarerIdAndBookingId(carerId, bookingId)
                                .orElseThrow(() -> new AssertionError("The new reservation lost its block"))
                                .getBlockToken());
            }
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(rounds, availabilityBlockRepository.findByCarerId(carerId).size());
    }

    private static void awaitLatch(CountDownLatch latch, String name) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for latch: " + name);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for latch: " + name, e);
        }
    }

    private static void waitUntilContendingThreadBlocksOnLock(Thread contender, Future<?> contenderFuture)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (contenderFuture.isDone()) {
                fail("Contending transaction completed before lock holder released its transaction");
            }
            Thread.State state = contender.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING || state == Thread.State.BLOCKED) {
                return;
            }
            Thread.onSpinWait();
            Thread.sleep(5);
        }
        fail("Timed out waiting for contending thread to block on FOR UPDATE row lock (last state: "
                + contender.getState() + ")");
    }
}
