package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.CarerAvailabilityBlock;
import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerIdempotencyRecordRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.carer.CarerDeleted;
import com.healthcare.staffing.shared.events.carer.CarerUpdated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static SanitasPrincipal orgAdmin(String sub, UUID orgId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal carerPrincipal(String sub, UUID orgId, UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    @Autowired
    private CarerRepository carerRepository;

    @Autowired
    private CarerAvailabilityBlockRepository availabilityBlockRepository;

    @Autowired
    private CarerIdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private javax.sql.DataSource dataSource;

    /** The tests use their own database address, like a deployment does. */
    @Test
    void anotherDatabaseAddressKeepsTheTimeLimits() {
        assertEquals("-c lock_timeout=3000 -c statement_timeout=4000",
                ((com.zaxxer.hikari.HikariDataSource) dataSource).getDataSourceProperties().get("options"));
    }

    @Test
    void createsCarerBlocksAvailabilityAndRejectsOverlap() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = orgAdmin("admin-sub-1", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Synthetic", "Carer", "synthetic.carer@example.test", "+440000000000",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        assertEquals(ORG_A, carer.getOrganisationId());
        assertEquals("admin-sub-1", carer.getCreatedBy());
        ArgumentCaptor<Object> createEventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("carer-events"), eq(carer.getId().toString()), createEventCaptor.capture());
        NewCarer createdEvent = assertInstanceOf(NewCarer.class, createEventCaptor.getValue());
        assertEquals(1, createdEvent.getSchemaVersion());
        assertNotNull(createdEvent.getOccurredAt());
        assertEquals(0L, createdEvent.getAggregateVersion());
        assertEquals(ORG_A, createdEvent.getOrganisationId());
        assertEquals(WorkAuthorization.UNRESTRICTED, createdEvent.getWorkAuthorization());
        assertEquals("ACTIVE", createdEvent.getStatus());
        assertEquals("admin-sub-1", createdEvent.getActorId());
        String createdJson = JsonMapper.builder().build().writeValueAsString(createdEvent);
        assertFalse(createdJson.contains("synthetic.carer@example.test"));
        assertFalse(createdJson.contains("+440000000000"));
        assertFalse(createdJson.contains("CITIZEN"));

        UUID bookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-04-01T08:00:00Z");
        Instant end= Instant.parse("2027-04-01T16:00:00Z");

        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId);
        var blocks = carerService.getCarerAvailabilityBlocks(admin, carer.getId());
        assertEquals(1, blocks.size());
        assertEquals("admin-sub-1", blocks.getFirst().getBlockedBy());

        DomainConflictException overlap = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofHours(1)), end.plus(java.time.Duration.ofHours(1)), UUID.randomUUID()));
        assertTrue(overlap.getMessage().contains("overlapping"));

        assertThrows(DomainValidationException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), end, start, UUID.randomUUID()));

        CarerUpdates updates = new CarerUpdates();
        updates.setMaxTravelDistance(45);
        updates.setLatitude(51.5074);
        updates.setLongitude(-0.1278);
        updates.setQualifications(List.of("BLS", "ACLS"));
        Carer updated = carerService.updateCarer(admin, carer.getId(), updates, "Relocated");
        assertEquals(45, updated.getMaxTravelDistance());
        assertEquals(51.5074, updated.getLatitude());
        assertEquals(-0.1278, updated.getLongitude());
        assertEquals("admin-sub-1", updated.getUpdatedBy());
        entityManager.flush();
        entityManager.clear();

        CarerUpdates secondUpdate = new CarerUpdates();
        secondUpdate.setQualifications(List.of("ICU"));
        carerService.updateCarer(admin, carer.getId(), secondUpdate, "Updated quals");
        entityManager.flush();
        entityManager.clear();

        Carer reloaded = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(List.of("ICU"), reloaded.getQualifications());

        PageResponse<CarerResponse> page = carerService.getCarers(admin, 0, 10);
        assertEquals(1, page.content().size());
        assertEquals(45, page.content().get(0).maxTravelDistance());
        assertEquals(51.5074, page.content().get(0).latitude());
        assertEquals(-0.1278, page.content().get(0).longitude());
        assertEquals(ORG_A, page.content().get(0).organisationId());

        // Cross-org admin sees 0 carers in ORG_B and cannot read/mutate ORG_A carer
        SanitasPrincipal orgBAdmin = orgAdmin("admin-b", ORG_B);
        assertEquals(0, carerService.getCarers(orgBAdmin, 0, 10).totalElements());
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarer(orgBAdmin, carer.getId()));
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarerAvailabilityBlocks(orgBAdmin, carer.getId()));
        assertThrows(DomainForbiddenException.class, () -> carerService.blockAvailability(orgBAdmin, carer.getId(), start.plus(java.time.Duration.ofDays(3)), end.plus(java.time.Duration.ofDays(3)), UUID.randomUUID()));

        // Carer self-scoping: can read/update own contact fields and travel preference within the SaaS cap,
        // CANNOT read another carer or self-modify admin-verified fields (status, grade, qualifications, visaStatus)
        SanitasPrincipal selfCarer = carerPrincipal("carer-self-sub", ORG_A, carer.getId());
        SanitasPrincipal otherCarer = carerPrincipal("carer-other-sub", ORG_A, UUID.randomUUID());
        assertEquals(carer.getId(), carerService.getCarer(selfCarer, carer.getId()).getId());
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarer(otherCarer, carer.getId()));
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarerAvailabilityBlocks(otherCarer, carer.getId()));

        CarerUpdates selfContactAndDistanceUpdate = new CarerUpdates();
        selfContactAndDistanceUpdate.setPhone("+440000000099");
        selfContactAndDistanceUpdate.setMaxTravelDistance(35);
        Carer updatedBySelf = carerService.updateCarer(
                selfCarer, carer.getId(), selfContactAndDistanceUpdate, "Updated phone and travel radius");
        assertEquals("+440000000099", updatedBySelf.getPhone());
        assertEquals(35, updatedBySelf.getMaxTravelDistance());
        assertEquals("carer-self-sub", updatedBySelf.getUpdatedBy());

        CarerUpdates statusEscalation = new CarerUpdates();
        statusEscalation.setStatus(Carer.CarerStatus.ACTIVE);
        assertThrows(DomainForbiddenException.class,
                () -> carerService.updateCarer(selfCarer, carer.getId(), statusEscalation, "self-promote"));

        CarerUpdates gradeEscalation = new CarerUpdates();
        gradeEscalation.setGrade("Senior RN");
        assertThrows(DomainForbiddenException.class,
                () -> carerService.updateCarer(selfCarer, carer.getId(), gradeEscalation, "self-grade"));

        CarerUpdates qualEscalation = new CarerUpdates();
        qualEscalation.setQualifications(List.of("ICU", "ACLS"));
        assertThrows(DomainForbiddenException.class,
                () -> carerService.updateCarer(selfCarer, carer.getId(), qualEscalation, "self-qual"));

        CarerUpdates visaEscalation = new CarerUpdates();
        visaEscalation.setVisaStatus("CITIZEN");
        assertThrows(DomainForbiddenException.class,
                () -> carerService.updateCarer(selfCarer, carer.getId(), visaEscalation, "self-visa"));

        // Exceeding the SaaS maxTravelDistance ceiling is rejected with 400 validation error
        CarerUpdates overCapDistance = new CarerUpdates();
        overCapDistance.setMaxTravelDistance(CarerService.DEFAULT_MAX_TRAVEL_DISTANCE_LIMIT + 1);
        assertThrows(DomainValidationException.class,
                () -> carerService.updateCarer(selfCarer, carer.getId(), overCapDistance, "over-cap"));
        assertThrows(DomainValidationException.class,
                () -> carerService.updateCarer(admin, carer.getId(), overCapDistance, "over-cap-admin"));

        // Facility manager without facility_ids claim fails closed on carer operations
        SanitasPrincipal unscopedFm = SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("fm-no-facilities")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarers(unscopedFm, 0, 10));
        assertThrows(DomainForbiddenException.class, () -> carerService.getCarer(unscopedFm, carer.getId()));
        assertThrows(DomainForbiddenException.class, () -> carerService.createCarer(
                unscopedFm, null, "Blocked", "FM", "blocked.fm@example.test", "+440000000088",
                "London", "RN", List.of("BLS"), "CITIZEN", 25));

        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(admin, carer.getId(), UUID.randomUUID()));
    }

    @Test
    void enforcesCarerStatusOnAvailabilityBlockingWhileAllowingUnblock() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = orgAdmin("admin-status", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Status", "Carer", "status.carer@example.test", "+440000000009",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        UUID existingBookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-06-01T08:00:00Z");
        Instant end= Instant.parse("2027-06-01T16:00:00Z");
        carerService.blockAvailability(admin, carer.getId(), start, end, existingBookingId);
        entityManager.flush();
        entityManager.clear();

        // Suspend carer: new availability blocks must be rejected, but unblocking an existing block still works
        carerService.updateCarerStatus(admin, carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance hold");
        entityManager.flush();
        entityManager.clear();

        Carer suspended = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(Carer.CarerStatus.SUSPENDED, suspended.getStatus());

        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofDays(1)), end.plus(java.time.Duration.ofDays(1)), UUID.randomUUID()));

        // Existing shift pullout/cancellation must still be able to release the block
        carerService.unblockAvailability(admin, carer.getId(), existingBookingId);
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(admin, carer.getId()).isEmpty());

        // INACTIVE carer also cannot accept new availability blocks
        carerService.updateCarerStatus(admin, carer.getId(), Carer.CarerStatus.INACTIVE, "On leave");
        entityManager.flush();
        entityManager.clear();
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofDays(2)), end.plus(java.time.Duration.ofDays(2)), UUID.randomUUID()));

        // Reinstating to ACTIVE allows blocking again
        carerService.updateCarerStatus(admin, carer.getId(), Carer.CarerStatus.ACTIVE, "Cleared");
        entityManager.flush();
        entityManager.clear();
        carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofDays(2)), end.plus(java.time.Duration.ofDays(2)), UUID.randomUUID());
        assertEquals(1, carerService.getCarerAvailabilityBlocks(admin, carer.getId()).size());
    }

    @Test
    void enforcesHalfOpenAvailabilityBoundaryMatrix() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = orgAdmin("admin-boundary", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Boundary", "Carer", "boundary.carer@example.test", "+440000000010",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        Instant baseStart= Instant.parse("2027-04-10T08:00:00Z");
        Instant baseEnd= Instant.parse("2027-04-10T16:00:00Z");
        carerService.blockAvailability(admin, carer.getId(), baseStart, baseEnd, UUID.randomUUID());

        // Exact overlap [08:00, 16:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), baseStart, baseEnd, UUID.randomUUID()));

        // Partial start overlap [06:00, 10:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(),
                        Instant.parse("2027-04-10T06:00:00Z"),
                        Instant.parse("2027-04-10T10:00:00Z"),
                        UUID.randomUUID()));

        // Partial end overlap [14:00, 18:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(),
                        Instant.parse("2027-04-10T14:00:00Z"),
                        Instant.parse("2027-04-10T18:00:00Z"),
                        UUID.randomUUID()));

        // Contained interval [10:00, 14:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(),
                        Instant.parse("2027-04-10T10:00:00Z"),
                        Instant.parse("2027-04-10T14:00:00Z"),
                        UUID.randomUUID()));

        // Enclosing interval [06:00, 18:00)
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(),
                        Instant.parse("2027-04-10T06:00:00Z"),
                        Instant.parse("2027-04-10T18:00:00Z"),
                        UUID.randomUUID()));

        // Back-to-back shift starting exactly at previous endTime [16:00, 22:00) SUCCEEDS
        carerService.blockAvailability(admin, carer.getId(),
                Instant.parse("2027-04-10T16:00:00Z"),
                Instant.parse("2027-04-10T22:00:00Z"),
                UUID.randomUUID());

        // Back-to-back shift ending exactly at previous startTime [04:00, 08:00) SUCCEEDS
        carerService.blockAvailability(admin, carer.getId(),
                Instant.parse("2027-04-10T04:00:00Z"),
                Instant.parse("2027-04-10T08:00:00Z"),
                UUID.randomUUID());

        assertEquals(3, carerService.getCarerAvailabilityBlocks(admin, carer.getId()).size());
    }

    @Test
    void initializesAndIncrementsCarerVersionOnUpdates() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = orgAdmin("admin-version", ORG_A);
        Carer created = carerService.createCarer(
                admin, null,
                "Version", "Carer", "version.carer@example.test", "+440000000011",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        assertEquals(0L, created.getVersion());

        CarerUpdates updates = new CarerUpdates();
        updates.setMaxTravelDistance(45);
        Carer afterFirstUpdate = carerService.updateCarer(admin, created.getId(), updates, "Relocated");
        assertEquals(1L, afterFirstUpdate.getVersion());

        // No-op update must not bump version
        CarerUpdates noOp = new CarerUpdates();
        noOp.setMaxTravelDistance(45);
        Carer afterNoOp = carerService.updateCarer(admin, created.getId(), noOp, "No change");
        assertEquals(1L, afterNoOp.getVersion());

        Carer afterStatusUpdate = carerService.updateCarerStatus(
                admin, created.getId(), Carer.CarerStatus.SUSPENDED, "Compliance review");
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

        SanitasPrincipal admin = orgAdmin("admin-idem-block", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Idempotent", "Blocker", "idem.blocker@example.test", "+440000000012",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        UUID bookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-09-01T08:00:00Z");
        Instant end= Instant.parse("2027-09-01T16:00:00Z");
        String key = "idem-block-key-1";

        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId, key);
        entityManager.flush();
        entityManager.clear();

        // Exact replay succeeds without creating a duplicate block or throwing overlap conflict
        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId, key);
        entityManager.flush();
        entityManager.clear();
        assertEquals(1, carerService.getCarerAvailabilityBlocks(admin, carer.getId()).size());

        // Exact replay still succeeds even if carer status changed afterward
        carerService.updateCarerStatus(admin, carer.getId(), Carer.CarerStatus.SUSPENDED, "Compliance review");
        entityManager.flush();
        entityManager.clear();
        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId, key);
        assertEquals(1, carerService.getCarerAvailabilityBlocks(admin, carer.getId()).size());

        // Reusing the same key with a different bookingId throws DomainConflictException
        DomainConflictException differentBooking = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start, end, UUID.randomUUID(), key));
        assertTrue(differentBooking.getMessage().contains("Idempotency-Key"));

        // Reusing the same key with a different time window throws DomainConflictException
        DomainConflictException differentWindow = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofHours(1)), end.plus(java.time.Duration.ofHours(1)), bookingId, key));
        assertTrue(differentWindow.getMessage().contains("Idempotency-Key"));

        // Reusing a BLOCK key for an UNBLOCK operation throws DomainConflictException
        DomainConflictException wrongOperation = assertThrows(DomainConflictException.class, () ->
                carerService.unblockAvailability(admin, carer.getId(), bookingId, key));
        assertTrue(wrongOperation.getMessage().contains("Idempotency-Key"));

        // Invalid key is rejected with DomainValidationException
        assertThrows(DomainValidationException.class, () ->
                carerService.blockAvailability(admin, carer.getId(), start.plus(java.time.Duration.ofDays(1)), end.plus(java.time.Duration.ofDays(1)),
                        UUID.randomUUID(), "invalid key with spaces"));
    }

    @Test
    void unblockAvailabilityReplaysIdempotentlyAndRejectsConflictingReuse() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal admin = orgAdmin("admin-idem-unblock", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Idempotent", "Unblocker", "idem.unblocker@example.test", "+440000000013",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        UUID bookingId = UUID.randomUUID();
        Instant start= Instant.parse("2027-09-02T08:00:00Z");
        Instant end= Instant.parse("2027-09-02T16:00:00Z");
        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId, "idem-block-for-unblock");
        entityManager.flush();
        entityManager.clear();

        String unblockKey = "idem-unblock-key-1";
        carerService.unblockAvailability(admin, carer.getId(), bookingId, unblockKey);
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(admin, carer.getId()).isEmpty());

        // Exact replay of unblock succeeds without throwing ResourceNotFoundException
        carerService.unblockAvailability(admin, carer.getId(), bookingId, unblockKey);
        entityManager.flush();
        entityManager.clear();
        assertTrue(carerService.getCarerAvailabilityBlocks(admin, carer.getId()).isEmpty());

        // Reusing the unblock key for a different booking throws DomainConflictException
        DomainConflictException differentBooking = assertThrows(DomainConflictException.class, () ->
                carerService.unblockAvailability(admin, carer.getId(), UUID.randomUUID(), unblockKey));
        assertTrue(differentBooking.getMessage().contains("Idempotency-Key"));
    }

    @Test
    void lateReleaseOfAnEarlierReservationLeavesTheNewerBlockInPlace() {
        CarerService carerService = newCarerService();
        SanitasPrincipal admin = orgAdmin("admin-token", ORG_A);
        UUID carerId = createCarer(carerService, admin, "token.retake@example.test");
        UUID bookingId = UUID.randomUUID();
        Instant start = Instant.parse("2027-09-03T08:00:00Z");
        Instant end = Instant.parse("2027-09-03T16:00:00Z");

        // The first reservation never got its block, so its first clean-up finds nothing and leaves no record
        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(admin, carerId, bookingId, "request-1:1:unblock", "request-1:1"));

        carerService.blockAvailability(admin, carerId, start, end, bookingId, "request-2:1:block", "request-2:1");
        entityManager.flush();
        entityManager.clear();

        // A second copy of the same clean-up arrives after the carer has taken the shift again
        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(admin, carerId, bookingId, "request-1:1:unblock", "request-1:1"));
        entityManager.clear();
        List<CarerAvailabilityBlock> blocks = availabilityBlockRepository.findByCarerId(carerId);
        assertEquals(1, blocks.size());
        assertEquals("request-2:1", blocks.getFirst().getBlockToken());

        // The owner of the block can release it, and repeating that is harmless
        carerService.unblockAvailability(admin, carerId, bookingId, "request-2:1:unblock", "request-2:1");
        carerService.unblockAvailability(admin, carerId, bookingId, "request-2:1:unblock", "request-2:1");
        entityManager.flush();
        entityManager.clear();
        assertTrue(availabilityBlockRepository.findByCarerId(carerId).isEmpty());
    }

    @Test
    void repeatedBlockWithATokenIsRefusedOnceTheBlockIsNoLongerHeld() {
        CarerService carerService = newCarerService();
        SanitasPrincipal admin = orgAdmin("admin-token-replay", ORG_A);
        UUID carerId = createCarer(carerService, admin, "token.replay@example.test");
        UUID bookingId = UUID.randomUUID();
        Instant start = Instant.parse("2027-09-04T08:00:00Z");
        Instant end = Instant.parse("2027-09-04T16:00:00Z");
        // The longest token the API accepts
        String token = "t".repeat(IdempotencyKeys.MAX_STORAGE_KEY_LENGTH);

        carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-1:block", token);
        carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-1:block", token);
        entityManager.flush();
        entityManager.clear();
        assertEquals(1, availabilityBlockRepository.findByCarerId(carerId).size());

        // The same key can't be reused for another reservation
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-1:block", "other"));

        carerService.unblockAvailability(admin, carerId, bookingId, "attempt-1:unblock", token);
        entityManager.flush();
        entityManager.clear();
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-1:block", token));
        // Leaving the token out of the repeated call doesn't get around the check
        assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-1:block"));
        assertTrue(availabilityBlockRepository.findByCarerId(carerId).isEmpty());

        // A new attempt reserves the time again
        carerService.blockAvailability(admin, carerId, start, end, bookingId, "attempt-2:block", "attempt-2");
        entityManager.flush();
        entityManager.clear();
        assertEquals(1, availabilityBlockRepository.findByCarerId(carerId).size());
    }

    @Test
    void blocksAndReleasesWithoutATokenKeepWorkingNextToTokens() {
        CarerService carerService = newCarerService();
        SanitasPrincipal admin = orgAdmin("admin-token-mixed", ORG_A);
        UUID carerId = createCarer(carerService, admin, "token.mixed@example.test");
        UUID bookingId = UUID.randomUUID();
        Instant start = Instant.parse("2027-09-05T08:00:00Z");
        Instant end = Instant.parse("2027-09-05T16:00:00Z");

        // A block made without a token, such as every block that exists today, is safe from a token release
        carerService.blockAvailability(admin, carerId, start, end, bookingId, null);
        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(admin, carerId, bookingId, null, "request-1:1"));
        carerService.unblockAvailability(admin, carerId, bookingId, null);
        assertTrue(availabilityBlockRepository.findByCarerId(carerId).isEmpty());

        // Removing a carer from a booking sends no token and still releases a block that has one
        carerService.blockAvailability(admin, carerId, start, end, bookingId, null, "request-1:1");
        carerService.unblockAvailability(admin, carerId, bookingId, null);
        entityManager.flush();
        entityManager.clear();
        assertTrue(availabilityBlockRepository.findByCarerId(carerId).isEmpty());
    }

    private CarerService newCarerService() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        return new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);
    }

    private static UUID createCarer(CarerService carerService, SanitasPrincipal admin, String email) {
        return carerService.createCarer(
                admin, null, "Synthetic", "Token", email, "+440000000014",
                "London", "RN", List.of("BLS"), "CITIZEN", 40).getId();
    }

    @Test
    void piiOnlyUpdateDoesNotEmitKafkaEventAndDeleteCarerEnforcesOrgAdminAndEmitsCarerDeleted() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);

        SanitasPrincipal orgAAdmin = orgAdmin("admin-a-delete", ORG_A);
        SanitasPrincipal orgBAdmin = orgAdmin("admin-b-delete", ORG_B);
        SanitasPrincipal fm = SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("fm-a")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG_A.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(UUID.randomUUID().toString()))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());

        Carer carer = carerService.createCarer(
                orgAAdmin, null,
                "Erase", "Me", "erase.me@example.test", "+440000000055",
                "London", "RN", List.of("BLS"), "CITIZEN", 30);
        UUID carerId = carer.getId();
        UUID futureBookingId = UUID.randomUUID();
        carerService.blockAvailability(orgAAdmin, carerId,
                Instant.parse("2027-10-01T08:00:00Z"),
                Instant.parse("2027-10-01T16:00:00Z"),
                futureBookingId);
        // Also add a historical/past block to prove past blocks do not block erasure
        carerService.blockAvailability(orgAAdmin, carerId,
                Instant.parse("2020-01-01T08:00:00Z"),
                Instant.parse("2020-01-01T16:00:00Z"),
                UUID.randomUUID());
        entityManager.flush();
        entityManager.clear();

        // Direct contact PII update persists to carer_db without emitting any Kafka event
        reset(kafkaTemplate);
        CarerUpdates contactOnly = new CarerUpdates();
        contactOnly.setEmail("updated.private@example.test");
        contactOnly.setPhone("+440000000099");
        carerService.updateCarer(orgAAdmin, carerId, contactOnly, "Contact update");
        entityManager.flush();
        entityManager.clear();
        assertEquals("updated.private@example.test", carerRepository.findById(carerId).orElseThrow().getEmail());
        verifyNoInteractions(kafkaTemplate);

        // Changing visaStatus across authorization tiers emits only derived WorkAuthorization (never raw visaStatus)
        CarerUpdates visaTierChange = new CarerUpdates();
        visaTierChange.setVisaStatus("WORK_VISA");
        carerService.updateCarer(orgAAdmin, carerId, visaTierChange, "Visa update");
        entityManager.flush();
        entityManager.clear();
        ArgumentCaptor<Object> updateCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("carer-events"), eq(carerId.toString()), updateCaptor.capture());
        CarerUpdated updatedEvent = assertInstanceOf(CarerUpdated.class, updateCaptor.getValue());
        assertEquals(WorkAuthorization.RESTRICTED, updatedEvent.getChanges().getWorkAuthorization());
        String updateJson = JsonMapper.builder().build().writeValueAsString(updatedEvent);
        assertFalse(updateJson.contains("WORK_VISA"));
        assertFalse(updateJson.contains("updated.private@example.test"));

        // Non-ORG_ADMIN and cross-org ORG_ADMIN are forbidden from deleting
        reset(kafkaTemplate);
        SanitasPrincipal selfCarer = carerPrincipal("self-del", ORG_A, carerId);
        assertThrows(DomainForbiddenException.class, () -> carerService.deleteCarer(selfCarer, carerId));
        assertThrows(DomainForbiddenException.class, () -> carerService.deleteCarer(fm, carerId));
        assertThrows(DomainForbiddenException.class, () -> carerService.deleteCarer(orgBAdmin, carerId));
        verifyNoInteractions(kafkaTemplate);

        // Future availability block blocks deletion with 409 Conflict (F2)
        DomainConflictException activeAssignmentEx = assertThrows(DomainConflictException.class,
                () -> carerService.deleteCarer(orgAAdmin, carerId));
        assertTrue(activeAssignmentEx.getMessage().contains("active or upcoming"));
        assertTrue(carerRepository.findById(carerId).isPresent());
        verifyNoInteractions(kafkaTemplate);

        // Release future block; past block remains and does NOT prevent deletion
        carerService.unblockAvailability(orgAAdmin, carerId, futureBookingId);
        entityManager.flush();
        entityManager.clear();

        // Same-org ORG_ADMIN deletes carer + past availability blocks and awaits broker confirmation
        when(kafkaTemplate.send(eq("carer-events"), eq(carerId.toString()), any(CarerDeleted.class)))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        carerService.deleteCarer(orgAAdmin, carerId);
        entityManager.flush();
        entityManager.clear();

        assertTrue(carerRepository.findById(carerId).isEmpty());
        assertTrue(availabilityBlockRepository.findByCarerId(carerId).isEmpty());

        ArgumentCaptor<Object> deleteCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("carer-events"), eq(carerId.toString()), deleteCaptor.capture());
        CarerDeleted deletedEvent = assertInstanceOf(CarerDeleted.class, deleteCaptor.getValue());
        assertEquals(1, deletedEvent.getSchemaVersion());
        assertEquals(carerId, deletedEvent.getCarerId());
        assertEquals(ORG_A, deletedEvent.getOrganisationId());
        assertEquals("admin-a-delete", deletedEvent.getActorId());
        assertTrue(deletedEvent.getAggregateVersion() > updatedEvent.getAggregateVersion(),
                "CarerDeleted aggregateVersion must strictly advance beyond the last CarerUpdated version (F5)");
    }

    @Test
    void coordinateUpdatesRequirePairAndLocationConsistencyAndPublishCoarseCoordinatesToKafka() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = orgAdmin("admin-geo", ORG_A);

        // Exact home coordinates persist in carer_db; Kafka NewCarer publishes 2-decimal coarse coords (~0.5mi, F3)
        Carer created = carerService.createCarer(
                admin, null,
                "Geo", "Nurse", "geo.nurse@example.test", "+44 7700 900201",
                "London", 51.5074, -0.1278, "RN", List.of("BLS"), "CITIZEN", 40);
        entityManager.flush();
        entityManager.clear();

        Carer reloaded = carerRepository.findById(created.getId()).orElseThrow();
        assertEquals(51.5074, reloaded.getLatitude());
        assertEquals(-0.1278, reloaded.getLongitude());

        ArgumentCaptor<Object> createCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("carer-events"), eq(created.getId().toString()), createCaptor.capture());
        NewCarer newCarerEvent = assertInstanceOf(NewCarer.class, createCaptor.getValue());
        assertEquals(51.51, newCarerEvent.getLatitude());
        assertEquals(-0.13, newCarerEvent.getLongitude());

        // Sending only latitude on update is rejected (never mixed with stale longitude; F2)
        reset(kafkaTemplate);
        CarerUpdates singleLat = new CarerUpdates();
        singleLat.setLatitude(53.4808);
        assertThrows(DomainValidationException.class,
                () -> carerService.updateCarer(admin, created.getId(), singleLat, "partial-coord"));

        // Changing location on a carer with coordinates without a new coordinate pair is rejected (F2)
        CarerUpdates locationWithoutCoords = new CarerUpdates();
        locationWithoutCoords.setLocation("Manchester");
        assertThrows(DomainValidationException.class,
                () -> carerService.updateCarer(admin, created.getId(), locationWithoutCoords, "stale-coords"));
        verifyNoInteractions(kafkaTemplate);

        // Tiny coordinate tweak within the same 2-decimal cell persists in DB without emitting a Kafka event
        CarerUpdates subCellMove = new CarerUpdates();
        subCellMove.setLatitude(51.5076);
        subCellMove.setLongitude(-0.1279);
        carerService.updateCarer(admin, created.getId(), subCellMove, "fine-adjust");
        entityManager.flush();
        entityManager.clear();
        assertEquals(51.5076, carerRepository.findById(created.getId()).orElseThrow().getLatitude());
        verifyNoInteractions(kafkaTemplate);

        // Moving to Manchester WITH coordinates persists exact DB values and emits coarse rounded Kafka values
        CarerUpdates validMove = new CarerUpdates();
        validMove.setLocation("Manchester");
        validMove.setLatitude(53.4808);
        validMove.setLongitude(-2.2426);
        carerService.updateCarer(admin, created.getId(), validMove, "Relocated");
        entityManager.flush();
        entityManager.clear();

        Carer moved = carerRepository.findById(created.getId()).orElseThrow();
        assertEquals("Manchester", moved.getLocation());
        assertEquals(53.4808, moved.getLatitude());
        assertEquals(-2.2426, moved.getLongitude());

        ArgumentCaptor<Object> updateCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("carer-events"), eq(created.getId().toString()), updateCaptor.capture());
        CarerUpdated updatedEvent = assertInstanceOf(CarerUpdated.class, updateCaptor.getValue());
        assertEquals("Manchester", updatedEvent.getChanges().getLocation());
        assertEquals(53.48, updatedEvent.getChanges().getLatitude());
        assertEquals(-2.24, updatedEvent.getChanges().getLongitude());
    }

    @Test
    void blockAvailabilityReplaysLegacyPreUtcIdempotencyFingerprintAcrossUpgrade() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = orgAdmin("admin-legacy-idem", ORG_A);

        Carer carer = carerService.createCarer(
                admin, null,
                "Legacy", "Replay", "legacy.replay@example.test", "+44 7700 900202",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        UUID bookingId = UUID.randomUUID();
        String key = "saga-upgrade:block";
        // Simulate pre-#29 fingerprint written using LocalDateTime.toString() (without :00Z)
        String legacyFingerprint = "BLOCK:" + carer.getId() + ":" + bookingId + ":2027-05-01T08:00:2027-05-01T16:00";
        idempotencyRecordRepository.saveAndFlush(
                new com.healthcare.staffing.carer.domain.CarerIdempotencyRecord(
                        key, "BLOCK", carer.getId(), bookingId, legacyFingerprint));
        entityManager.flush();
        entityManager.clear();

        // Replaying with the matching UTC Instant must succeed idempotently (no 409)
        assertDoesNotThrow(() -> carerService.blockAvailability(
                admin, carer.getId(),
                Instant.parse("2027-05-01T08:00:00Z"),
                Instant.parse("2027-05-01T16:00:00Z"),
                bookingId, key));

        // Replaying with a different UTC Instant must still fail with 409 Conflict
        assertThrows(DomainConflictException.class, () -> carerService.blockAvailability(
                admin, carer.getId(),
                Instant.parse("2027-05-01T09:00:00Z"),
                Instant.parse("2027-05-01T17:00:00Z"),
                bookingId, key));
    }

    @Test
    void releaseBookingBlocksIsReconcilerOnlyScopedToTheBookingAndSafeToRepeat() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(
                carerRepository, availabilityBlockRepository, idempotencyRecordRepository, kafkaTemplate);
        SanitasPrincipal admin = orgAdmin("admin-release", ORG_A);
        Carer carer = carerService.createCarer(
                admin, null,
                "Release", "Carer", "release.carer@example.test", "+440000000010",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);
        UUID bookingId = UUID.randomUUID();
        UUID otherBookingId = UUID.randomUUID();
        Instant start = Instant.parse("2027-07-01T08:00:00Z");
        Instant end = Instant.parse("2027-07-01T16:00:00Z");
        carerService.blockAvailability(admin, carer.getId(), start, end, bookingId);
        carerService.blockAvailability(admin, carer.getId(),
                start.plus(java.time.Duration.ofDays(1)), end.plus(java.time.Duration.ofDays(1)), otherBookingId);

        assertThrows(DomainForbiddenException.class,
                () -> carerService.releaseBookingBlocks(admin, bookingId));

        SanitasPrincipal reconciler = SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("booking-orchestration-reconciler")
                .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, "booking-orchestration-reconciler")
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
        assertEquals(List.of(carer.getId()), carerService.releaseBookingBlocks(reconciler, bookingId));
        assertEquals(List.of(), carerService.releaseBookingBlocks(reconciler, bookingId));
        assertEquals(List.of(otherBookingId), availabilityBlockRepository.findByCarerId(carer.getId()).stream()
                .map(CarerAvailabilityBlock::getBookingId).toList());
    }
}
