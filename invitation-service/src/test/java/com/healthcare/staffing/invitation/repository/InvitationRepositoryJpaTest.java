package com.healthcare.staffing.invitation.repository;

import static org.junit.jupiter.api.Assertions.assertThrows;
import org.springframework.dao.DataIntegrityViolationException;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:invitation_jpa_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration,classpath:db/vendor/h2",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class InvitationRepositoryJpaTest {

    @Autowired
    private InvitationRepository invitationRepository;

    @Autowired
    private InvitationIdempotencyRecordRepository idempotencyRecordRepository;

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
    void persistsAndQueriesInvitationsSoftReasonsAndIdempotencyRecordsAgainstFlywaySchema() {
        UUID orgId = UUID.randomUUID();
        UUID fac1 = UUID.randomUUID();
        UUID fac2 = UUID.randomUUID();
        UUID booking1 = UUID.randomUUID();
        UUID booking2 = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        Invitation inv1 = new Invitation(
                UUID.randomUUID(), orgId, fac1, booking1, carerId,
                new BigDecimal("123456789.50"),
                "Preferred nurse for ICU ward",
                List.of("EXCEEDS_CARER_TRAVEL_RADIUS"),
                expiresAt,
                "fm-sub-1",
                createdAt);
        Invitation inv2 = new Invitation(
                UUID.randomUUID(), orgId, fac2, booking2, carerId,
                new BigDecimal("42.00"),
                null,
                List.of(),
                expiresAt,
                "fm-sub-2",
                createdAt.plusSeconds(60));
        inv2.setStatus(InvitationStatus.DECLINED);

        invitationRepository.saveAndFlush(inv1);
        invitationRepository.saveAndFlush(inv2);
        idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                "idem-jpa-1", "CREATE", inv1.getId(), "CREATE:abc123", createdAt));

        entityManager.clear();

        Invitation reloaded = invitationRepository.findById(inv1.getId()).orElseThrow();
        assertEquals(InvitationStatus.PENDING, reloaded.getStatus());
        assertEquals(new BigDecimal("123456789.50"), reloaded.getOfferedHourlyRate());
        assertEquals(List.of("EXCEEDS_CARER_TRAVEL_RADIUS"), reloaded.getSoftExclusionReasons());
        assertEquals(0L, reloaded.aggregateVersion());

        assertTrue(invitationRepository.existsByBookingIdAndCarerIdAndStatus(booking1, carerId, InvitationStatus.PENDING));
        assertFalse(invitationRepository.existsByBookingIdAndCarerIdAndStatus(booking2, carerId, InvitationStatus.PENDING));
        assertEquals(1L, invitationRepository.countByBookingIdAndStatus(booking1, InvitationStatus.PENDING));

        PageRequest pageable = PageRequest.of(0, 10, Sort.by(Sort.Order.desc("createdAt")));
        Page<Invitation> fac1Only = invitationRepository.findByCarerIdAndOrganisationIdAndFacilityIdIn(
                carerId, orgId, Set.of(fac1), pageable);
        assertEquals(1, fac1Only.getTotalElements());
        assertEquals(inv1.getId(), fac1Only.getContent().getFirst().getId());

        Page<Invitation> declinedOnly = invitationRepository.findByCarerIdAndOrganisationIdAndStatus(
                carerId, orgId, InvitationStatus.DECLINED, pageable);
        assertEquals(1, declinedOnly.getTotalElements());
        assertEquals(inv2.getId(), declinedOnly.getContent().getFirst().getId());

        InvitationIdempotencyRecord record = idempotencyRecordRepository.findById("idem-jpa-1").orElseThrow();
        assertTrue(record.matches("CREATE", "CREATE:abc123"));
        assertEquals(inv1.getId(), record.getInvitationId());
    }

    @Test
    void queriesPreparingAbortedLockLifecycleAndDeletesIdempotencyByInvitationId() {
        UUID orgId = UUID.randomUUID();
        UUID fac1 = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        UUID carer1 = UUID.randomUUID();
        UUID carer2 = UUID.randomUUID();
        Instant createdAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant expiresAt = Instant.parse("2027-05-02T08:00:00Z");

        Invitation preparing = Invitation.preparing(
                UUID.randomUUID(), orgId, fac1, bookingId, carer1,
                new BigDecimal("40.00"), 3L, "Preparing", List.of(), expiresAt, "fm-sub-1", createdAt);
        Invitation pendingUnsynced = new Invitation(
                UUID.randomUUID(), orgId, fac1, bookingId, carer2,
                new BigDecimal("40.00"), "Legacy pending", List.of(), expiresAt, "fm-sub-1", createdAt);
        Invitation aborted = Invitation.preparing(
                UUID.randomUUID(), orgId, fac1, UUID.randomUUID(), carer1,
                new BigDecimal("40.00"), 1L, null, List.of(), expiresAt, "fm-sub-1", createdAt);
        aborted.setStatus(InvitationStatus.ABORTED);
        aborted.setLockReleasePending(true);
        Invitation endedByOldVersion = new Invitation(
                UUID.randomUUID(), orgId, fac1, UUID.randomUUID(), carer1,
                new BigDecimal("40.00"), null, List.of(), expiresAt, "fm-sub-1", createdAt);
        endedByOldVersion.setStatus(InvitationStatus.DECLINED);
        endedByOldVersion.setLockSynced(true);
        endedByOldVersion.setLockReleasePending(false);

        invitationRepository.saveAllAndFlush(List.of(preparing, pendingUnsynced, aborted, endedByOldVersion));
        idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                "idem-prep-1", "CREATE", preparing.getId(), "CREATE:fp", createdAt));
        entityManager.clear();

        // Active status counts include PREPARING + PENDING
        assertTrue(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(
                bookingId, carer1, InvitationStatus.ACTIVE_STATUSES));
        assertEquals(2L, invitationRepository.countByBookingIdAndStatusIn(
                bookingId, InvitationStatus.ACTIVE_STATUSES));

        // Visible list excludes PREPARING and ABORTED
        PageRequest pageable = PageRequest.of(0, 10, Sort.by(Sort.Order.desc("createdAt")));
        Page<Invitation> visibleShift = invitationRepository.findByBookingIdAndOrganisationIdAndStatusIn(
                bookingId, orgId, InvitationStatus.VISIBLE_STATUSES, pageable);
        assertEquals(1, visibleShift.getTotalElements());
        assertEquals(pendingUnsynced.getId(), visibleShift.getContent().getFirst().getId());

        Page<Invitation> visibleCarer = invitationRepository.findByCarerIdAndOrganisationIdAndStatusIn(
                carer1, orgId, InvitationStatus.VISIBLE_STATUSES, pageable);
        assertEquals(1, visibleCarer.getTotalElements());
        assertEquals(endedByOldVersion.getId(), visibleCarer.getContent().getFirst().getId());

        // Maintenance queries find stuck PREPARING, pending/legacy-synced releases, and unsynced PENDING rows
        List<Invitation> stuck = invitationRepository.findByStatusAndCreatedAtLessThanEqual(
                InvitationStatus.PREPARING, createdAt.plusSeconds(60), PageRequest.of(0, 50));
        assertEquals(1, stuck.size());
        assertEquals(preparing.getId(), stuck.getFirst().getId());
        assertEquals(3L, stuck.getFirst().effectiveShiftTermsVersion());

        List<Invitation> releasePending = invitationRepository.findInvitationsNeedingLockRelease(
                InvitationStatus.ACTIVE_STATUSES, PageRequest.of(0, 50));
        assertEquals(2, releasePending.size());
        assertTrue(releasePending.stream().anyMatch(i -> i.getId().equals(aborted.getId())));
        assertTrue(releasePending.stream().anyMatch(i -> i.getId().equals(endedByOldVersion.getId())));

        List<Invitation> backfillCandidates = invitationRepository
                .findByStatusAndLockSyncedFalseAndExpiresAtAfter(
                        InvitationStatus.PENDING, createdAt.plusSeconds(10), PageRequest.of(0, 50));
        assertEquals(1, backfillCandidates.size());
        assertEquals(pendingUnsynced.getId(), backfillCandidates.getFirst().getId());

        // deleteByInvitationId removes idempotency row for cleanup
        assertEquals(1, idempotencyRecordRepository.deleteByInvitationId(preparing.getId()));
        entityManager.flush();
        assertTrue(idempotencyRecordRepository.findById("idem-prep-1").isEmpty());
    }

    @Test
    void reusingAnIdempotencyKeyFailsInsteadOfOverwritingTheRecord() {
        idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                "shared-key", "CREATE", UUID.randomUUID(), "fingerprint-1", Instant.now()));
        entityManager.clear();

        assertThrows(DataIntegrityViolationException.class, () ->
                idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                        "shared-key", "CREATE", UUID.randomUUID(), "fingerprint-2", Instant.now())));
    }
}
