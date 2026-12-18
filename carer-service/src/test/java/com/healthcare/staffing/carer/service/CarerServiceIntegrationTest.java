package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerIdempotencyRecordRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DataJpaTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:carer_test_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CarerServiceIntegrationTest {

    @Autowired
    private CarerRepository carerRepository;

    @Autowired
    private CarerAvailabilityBlockRepository availabilityBlockRepository;

    @Autowired
    private CarerIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void createsCarerBlocksAvailabilityAndRejectsOverlap() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Synthetic", "Carer", "synthetic.carer@example.test", "+440000000000",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        verify(kafkaTemplate).send(eq("carer-events"), eq(carer.getId().toString()), any());

        UUID bookingId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 4, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 4, 1, 16, 0);

        carerService.blockAvailability(carer.getId(), start, end, bookingId, "synthetic-admin");
        assertEquals(1, carerService.getCarerAvailabilityBlocks(carer.getId()).size());

        DomainConflictException overlap = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusHours(1), end.plusHours(1), UUID.randomUUID(), "synthetic-admin"));
        assertTrue(overlap.getMessage().contains("overlapping"));

        assertThrows(DomainValidationException.class, () ->
                carerService.blockAvailability(carer.getId(), end, start, UUID.randomUUID(), "synthetic-admin"));

        CarerUpdates updates = new CarerUpdates();
        updates.setMaxTravelDistance(75);
        updates.setQualifications(List.of("BLS", "ACLS"));
        Carer updated = carerService.updateCarer(carer.getId(), updates, "Relocated");
        assertEquals(75, updated.getMaxTravelDistance());
        entityManager.flush();
        entityManager.clear();

        CarerUpdates secondUpdate = new CarerUpdates();
        secondUpdate.setQualifications(List.of("ICU"));
        carerService.updateCarer(carer.getId(), secondUpdate, "Updated quals");
        entityManager.flush();
        entityManager.clear();

        Carer reloaded = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(List.of("ICU"), reloaded.getQualifications());

        PageResponse<CarerResponse> page = carerService.getCarers(0, 10);
        assertEquals(1, page.content().size());
        assertEquals(75, page.content().get(0).maxTravelDistance());

        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(carer.getId(), UUID.randomUUID(), "synthetic-admin"));
    }

    @Test
    void enforcesCarerStatusOnAvailabilityBlockingWhileAllowingUnblock() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Status", "Carer", "status.carer@example.test", "+440000000009",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        UUID existingBookingId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 6, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 6, 1, 16, 0);
        carerService.blockAvailability(carer.getId(), start, end, existingBookingId, "admin");
        entityManager.flush();
        entityManager.clear();

        // Suspend carer: new availability blocks must be rejected, but unblocking an existing block still works
        carerService.updateCarerStatus(carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance hold");
        entityManager.flush();
        entityManager.clear();

        Carer suspended = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(Carer.CarerStatus.SUSPENDED, suspended.getStatus());

        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusDays(1), end.plusDays(1), UUID.randomUUID(), "admin"));

        // Existing shift pullout/cancellation must still be able to release the block
        carerService.unblockAvailability(carer.getId(), existingBookingId, "admin");
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(carer.getId()).isEmpty());

        // INACTIVE carer also cannot accept new availability blocks
        carerService.updateCarerStatus(carer.getId(), Carer.CarerStatus.INACTIVE, "On leave");
        entityManager.flush();
        entityManager.clear();
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusDays(2), end.plusDays(2), UUID.randomUUID(), "admin"));

        // Reinstating to ACTIVE allows blocking again
        carerService.updateCarerStatus(carer.getId(), Carer.CarerStatus.ACTIVE, "Cleared");
        entityManager.flush();
        entityManager.clear();
        carerService.blockAvailability(carer.getId(), start.plusDays(2), end.plusDays(2), UUID.randomUUID(), "admin");
        assertEquals(1, carerService.getCarerAvailabilityBlocks(carer.getId()).size());
    }

    @Test
    void enforcesHalfOpenAvailabilityBoundaryMatrix() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Boundary", "Carer", "boundary.carer@example.test", "+440000000010",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        LocalDateTime baseStart = LocalDateTime.of(2027, 4, 10, 8, 0);
        LocalDateTime baseEnd = LocalDateTime.of(2027, 4, 10, 16, 0);
        carerService.blockAvailability(carer.getId(), baseStart, baseEnd, UUID.randomUUID(), "synthetic-admin");

        // Exact overlap [08:00, 16:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), baseStart, baseEnd, UUID.randomUUID(), "synthetic-admin"));

        // Partial start overlap [06:00, 10:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(),
                        LocalDateTime.of(2027, 4, 10, 6, 0),
                        LocalDateTime.of(2027, 4, 10, 10, 0),
                        UUID.randomUUID(), "synthetic-admin"));

        // Partial end overlap [14:00, 18:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(),
                        LocalDateTime.of(2027, 4, 10, 14, 0),
                        LocalDateTime.of(2027, 4, 10, 18, 0),
                        UUID.randomUUID(), "synthetic-admin"));

        // Contained interval [10:00, 14:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(),
                        LocalDateTime.of(2027, 4, 10, 10, 0),
                        LocalDateTime.of(2027, 4, 10, 14, 0),
                        UUID.randomUUID(), "synthetic-admin"));

        // Enclosing interval [06:00, 18:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(),
                        LocalDateTime.of(2027, 4, 10, 6, 0),
                        LocalDateTime.of(2027, 4, 10, 18, 0),
                        UUID.randomUUID(), "synthetic-admin"));

        // Back-to-back shift starting exactly at previous endTime [16:00, 22:00) SUCCEEDS
        carerService.blockAvailability(carer.getId(),
                LocalDateTime.of(2027, 4, 10, 16, 0),
                LocalDateTime.of(2027, 4, 10, 22, 0),
                UUID.randomUUID(), "synthetic-admin");

        // Back-to-back shift ending exactly at previous startTime [04:00, 08:00) SUCCEEDS
        carerService.blockAvailability(carer.getId(),
                LocalDateTime.of(2027, 4, 10, 4, 0),
                LocalDateTime.of(2027, 4, 10, 8, 0),
                UUID.randomUUID(), "synthetic-admin");

        assertEquals(3, carerService.getCarerAvailabilityBlocks(carer.getId()).size());
    }

    @Test
    void initializesAndIncrementsCarerVersionOnUpdates() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer created = carerService.createCarer(
                "Version", "Carer", "version.carer@example.test", "+440000000011",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        assertEquals(0L, created.getVersion());

        CarerUpdates updates = new CarerUpdates();
        updates.setMaxTravelDistance(60);
        Carer afterFirstUpdate = carerService.updateCarer(created.getId(), updates, "Relocated");
        assertEquals(1L, afterFirstUpdate.getVersion());

        // No-op update must not bump version
        CarerUpdates noOp = new CarerUpdates();
        noOp.setMaxTravelDistance(60);
        Carer afterNoOp = carerService.updateCarer(created.getId(), noOp, "No change");
        assertEquals(1L, afterNoOp.getVersion());

        Carer afterStatusUpdate = carerService.updateCarerStatus(
                created.getId(), Carer.CarerStatus.SUSPENDED, "Compliance review");
        assertEquals(2L, afterStatusUpdate.getVersion());

        entityManager.flush();
        entityManager.clear();

        Carer reloaded = carerRepository.findById(created.getId()).orElseThrow();
        assertEquals(2L, reloaded.getVersion());
    }

    @Test
    void blockAvailabilityReplaysIdempotentlyAndRejectsConflictingReuse() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Idempotent", "Blocker", "idem.blocker@example.test", "+440000000012",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        UUID bookingId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 9, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 9, 1, 16, 0);
        String key = "idem-block-key-1";

        carerService.blockAvailability(carer.getId(), start, end, bookingId, "orchestrator", key);
        entityManager.flush();
        entityManager.clear();

        // Exact replay succeeds without creating a duplicate block or throwing overlap conflict
        carerService.blockAvailability(carer.getId(), start, end, bookingId, "orchestrator", key);
        entityManager.flush();
        entityManager.clear();
        assertEquals(1, carerService.getCarerAvailabilityBlocks(carer.getId()).size());

        // Exact replay still succeeds even if carer status changed afterward
        carerService.updateCarerStatus(carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance review");
        entityManager.flush();
        entityManager.clear();
        carerService.blockAvailability(carer.getId(), start, end, bookingId, "orchestrator", key);
        assertEquals(1, carerService.getCarerAvailabilityBlocks(carer.getId()).size());

        // Reusing the same key with a different bookingId throws DomainConflictException
        DomainConflictException differentBooking = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start, end, UUID.randomUUID(), "orchestrator", key));
        assertTrue(differentBooking.getMessage().contains("Idempotency-Key"));

        // Reusing the same key with a different time window throws DomainConflictException
        DomainConflictException differentWindow = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusHours(1), end.plusHours(1), bookingId, "orchestrator", key));
        assertTrue(differentWindow.getMessage().contains("Idempotency-Key"));

        // Reusing a BLOCK key for an UNBLOCK operation throws DomainConflictException
        DomainConflictException wrongOperation = assertThrows(DomainConflictException.class, () ->
                carerService.unblockAvailability(carer.getId(), bookingId, "orchestrator", key));
        assertTrue(wrongOperation.getMessage().contains("Idempotency-Key"));

        // Invalid key is rejected with DomainValidationException
        assertThrows(DomainValidationException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusDays(1), end.plusDays(1),
                        UUID.randomUUID(), "orchestrator", "invalid key with spaces"));
    }

    @Test
    void unblockAvailabilityReplaysIdempotentlyAndRejectsConflictingReuse() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Idempotent", "Unblocker", "idem.unblocker@example.test", "+440000000013",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        UUID bookingId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 9, 2, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 9, 2, 16, 0);
        carerService.blockAvailability(carer.getId(), start, end, bookingId, "orchestrator", "idem-block-for-unblock");
        entityManager.flush();
        entityManager.clear();

        String unblockKey = "idem-unblock-key-1";
        carerService.unblockAvailability(carer.getId(), bookingId, "orchestrator", unblockKey);
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(carer.getId()).isEmpty());

        // Exact replay of unblock succeeds without throwing ResourceNotFoundException
        carerService.unblockAvailability(carer.getId(), bookingId, "orchestrator", unblockKey);
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(carer.getId()).isEmpty());

        // Reusing the unblock key for a different booking throws DomainConflictException
        DomainConflictException differentBooking = assertThrows(DomainConflictException.class, () ->
                carerService.unblockAvailability(carer.getId(), UUID.randomUUID(), "orchestrator", unblockKey));
        assertTrue(differentBooking.getMessage().contains("Idempotency-Key"));
    }
}
