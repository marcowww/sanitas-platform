package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.error.DomainConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
    private PlatformTransactionManager transactionManager;

    private CarerService newCarerService() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        return new CarerService(carerRepository, availabilityBlockRepository, kafkaTemplate);
    }

    private Carer createCommittedCarer(CarerService carerService, TransactionTemplate txTemplate, String prefix) {
        return txTemplate.execute(status -> carerService.createCarer(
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

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        CopyOnWriteArrayList<Throwable> unexpected = new CopyOnWriteArrayList<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Runnable firstAttempt = () -> {
                ready.countDown();
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                            carer.getId(),
                            LocalDateTime.of(2027, 8, 1, 8, 0),
                            LocalDateTime.of(2027, 8, 1, 16, 0),
                            UUID.randomUUID(),
                            "synthetic-orchestrator-1"));
                    successes.incrementAndGet();
                } catch (DomainConflictException | DataIntegrityViolationException e) {
                    conflicts.incrementAndGet();
                } catch (Throwable t) {
                    unexpected.add(t);
                }
            };

            Runnable secondAttempt = () -> {
                ready.countDown();
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                            carer.getId(),
                            LocalDateTime.of(2027, 8, 1, 12, 0),
                            LocalDateTime.of(2027, 8, 1, 20, 0),
                            UUID.randomUUID(),
                            "synthetic-orchestrator-2"));
                    successes.incrementAndGet();
                } catch (DomainConflictException | DataIntegrityViolationException e) {
                    conflicts.incrementAndGet();
                } catch (Throwable t) {
                    unexpected.add(t);
                }
            };

            Future<?> f1 = executor.submit(firstAttempt);
            Future<?> f2 = executor.submit(secondAttempt);

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertTrue(unexpected.isEmpty(), () -> "Unexpected errors: " + unexpected);
        assertEquals(1, successes.get(), "Exactly one overlapping availability block must succeed");
        assertEquals(1, conflicts.get(), "Exactly one overlapping availability block must fail with conflict");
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
                            carer.getId(),
                            LocalDateTime.of(2027, 8, 2, 8, 0),
                            LocalDateTime.of(2027, 8, 2, 16, 0),
                            UUID.randomUUID(),
                            "synthetic-orchestrator-1"));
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
                            carer.getId(),
                            LocalDateTime.of(2027, 8, 2, 16, 0),
                            LocalDateTime.of(2027, 8, 2, 22, 0),
                            UUID.randomUUID(),
                            "synthetic-orchestrator-2"));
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
        CountDownLatch blockAttemptStarted = new CountDownLatch(1);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> suspendFuture = executor.submit(() -> txTemplate.executeWithoutResult(status -> {
                carerService.updateCarerStatus(carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance hold");
                suspensionLockedRow.countDown();
                try {
                    assertTrue(blockAttemptStarted.await(5, TimeUnit.SECONDS));
                    // Hold the FOR UPDATE lock briefly so blockAvailability queues behind the suspension tx
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }));

            Future<DomainConflictException> blockFuture = executor.submit(() -> {
                assertTrue(suspensionLockedRow.await(5, TimeUnit.SECONDS));
                blockAttemptStarted.countDown();
                return assertThrows(DomainConflictException.class, () ->
                        txTemplate.executeWithoutResult(status -> carerService.blockAvailability(
                                carer.getId(),
                                LocalDateTime.of(2027, 8, 3, 8, 0),
                                LocalDateTime.of(2027, 8, 3, 16, 0),
                                UUID.randomUUID(),
                                "synthetic-orchestrator")));
            });

            suspendFuture.get(10, TimeUnit.SECONDS);
            DomainConflictException conflict = blockFuture.get(10, TimeUnit.SECONDS);
            assertTrue(conflict.getMessage().contains("not active"));
        } finally {
            executor.shutdownNow();
        }

        Carer reloaded = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(Carer.CarerStatus.SUSPENDED, reloaded.getStatus());
        assertTrue(availabilityBlockRepository.findByCarerId(carer.getId()).isEmpty(),
                "No availability block may commit after suspension");
    }
}
