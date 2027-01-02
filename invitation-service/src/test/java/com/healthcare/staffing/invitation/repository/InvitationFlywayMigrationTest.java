package com.healthcare.staffing.invitation.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class InvitationFlywayMigrationTest {

    private static SingleConnectionDataSource newIsolatedH2PostgresDataSource(String name) {
        String url = "jdbc:h2:mem:" + name + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        return new SingleConnectionDataSource(url, "sa", "", true);
    }

    @Test
    void freshDatabaseAppliesMigrationsAndEnforcesInvitationConstraints() throws Exception {
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("invitation_fresh");
        try {
            MigrateResult result = Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration", "classpath:db/vendor/h2")
                    .baselineOnMigrate(true)
                    .baselineVersion("1")
                    .load()
                    .migrate();

            assertTrue(result.success);
            assertEquals(5, result.migrationsExecuted);
            assertEquals("5", result.targetSchemaVersion);

            UUID invitationId = UUID.randomUUID();
            UUID orgId = UUID.randomUUID();
            UUID facilityId = UUID.randomUUID();
            UUID bookingId = UUID.randomUUID();
            UUID carerId = UUID.randomUUID();
            Timestamp createdAt = Timestamp.from(Instant.parse("2027-05-01T08:00:00Z"));
            Timestamp expiresAt = Timestamp.from(Instant.parse("2027-05-02T08:00:00Z"));

            try (Connection conn = ds.getConnection()) {
                // Valid PENDING invitation inserts cleanly with default version = 0 and offered hourly rate
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, message, expires_at, invited_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'PENDING', 38.50, 'Preferred ward nurse', ?, 'fm-sub-1', ?)")) {
                    ps.setObject(1, invitationId);
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setObject(4, bookingId);
                    ps.setObject(5, carerId);
                    ps.setTimestamp(6, expiresAt);
                    ps.setTimestamp(7, createdAt);
                    assertEquals(1, ps.executeUpdate());
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status, offered_hourly_rate, version, invited_by, shift_terms_version, lock_synced, lock_release_pending FROM invitations WHERE id = ?")) {
                    ps.setObject(1, invitationId);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals("PENDING", rs.getString("status"));
                        assertEquals(new java.math.BigDecimal("38.50"), rs.getBigDecimal("offered_hourly_rate"));
                        assertEquals(0L, rs.getLong("version"));
                        assertEquals("fm-sub-1", rs.getString("invited_by"));
                        assertNull(rs.getObject("shift_terms_version"));
                        assertFalse(rs.getBoolean("lock_synced"));
                        assertFalse(rs.getBoolean("lock_release_pending"));
                    }
                }

                // PREPARING and ABORTED internal statuses are allowed by chk_invitations_status (V4)
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, shift_terms_version, lock_synced, lock_release_pending, expires_at, invited_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'PREPARING', 38.50, 2, FALSE, FALSE, ?, 'fm-sub-1', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setObject(4, UUID.randomUUID());
                    ps.setObject(5, carerId);
                    ps.setTimestamp(6, expiresAt);
                    ps.setTimestamp(7, createdAt);
                    assertEquals(1, ps.executeUpdate());
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, lock_synced, lock_release_pending, expires_at, invited_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'ABORTED', 38.50, FALSE, TRUE, ?, 'fm-sub-1', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setObject(4, UUID.randomUUID());
                    ps.setObject(5, carerId);
                    ps.setTimestamp(6, expiresAt);
                    ps.setTimestamp(7, createdAt);
                    assertEquals(1, ps.executeUpdate());
                }

                // The offered rate must hold anything booking-service can store (NUMERIC(38,2))
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, expires_at, invited_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'PENDING', 100000000.00, ?, 'fm-sub-1', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setObject(4, UUID.randomUUID());
                    ps.setObject(5, carerId);
                    ps.setTimestamp(6, expiresAt);
                    ps.setTimestamp(7, createdAt);
                    assertEquals(1, ps.executeUpdate());
                }

                // Soft exclusion reason FK inserts cleanly
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitation_soft_exclusion_reasons (invitation_id, reason) VALUES (?, 'EXCEEDS_CARER_TRAVEL_RADIUS')")) {
                    ps.setObject(1, invitationId);
                    assertEquals(1, ps.executeUpdate());
                }

                // Idempotency table enforces primary key uniqueness
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO invitation_idempotency_records (idempotency_key, operation, invitation_id, request_fingerprint, created_at) " +
                        "VALUES ('inv-idem-1', 'CREATE', ?, 'CREATE:fp', ?)")) {
                    ps.setObject(1, invitationId);
                    ps.setTimestamp(2, createdAt);
                    assertEquals(1, ps.executeUpdate());
                }
                assertThrows(SQLException.class, () -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO invitation_idempotency_records (idempotency_key, operation, invitation_id, request_fingerprint, created_at) " +
                            "VALUES ('inv-idem-1', 'CREATE', ?, 'CREATE:fp', ?)")) {
                        ps.setObject(1, invitationId);
                        ps.setTimestamp(2, createdAt);
                        ps.executeUpdate();
                    }
                });

                // Negative check 1: invalid status rejected by chk_invitations_status
                assertThrows(SQLException.class, () -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, expires_at, invited_by, created_at) " +
                            "VALUES (?, ?, ?, ?, ?, 'INVALID', 35.00, ?, 'fm-sub-1', ?)")) {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, orgId);
                        ps.setObject(3, facilityId);
                        ps.setObject(4, bookingId);
                        ps.setObject(5, carerId);
                        ps.setTimestamp(6, expiresAt);
                        ps.setTimestamp(7, createdAt);
                        ps.executeUpdate();
                    }
                });

                // Negative check 2: non-positive offered_hourly_rate rejected by chk_invitations_offered_hourly_rate_positive
                assertThrows(SQLException.class, () -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, expires_at, invited_by, created_at) " +
                            "VALUES (?, ?, ?, ?, ?, 'PENDING', 0.00, ?, 'fm-sub-1', ?)")) {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, orgId);
                        ps.setObject(3, facilityId);
                        ps.setObject(4, bookingId);
                        ps.setObject(5, carerId);
                        ps.setTimestamp(6, expiresAt);
                        ps.setTimestamp(7, createdAt);
                        ps.executeUpdate();
                    }
                });

                // Negative check 3: expires_at <= created_at rejected by chk_invitations_expiry_after_create
                assertThrows(SQLException.class, () -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, expires_at, invited_by, created_at) " +
                            "VALUES (?, ?, ?, ?, ?, 'PENDING', 35.00, ?, 'fm-sub-1', ?)")) {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, orgId);
                        ps.setObject(3, facilityId);
                        ps.setObject(4, bookingId);
                        ps.setObject(5, carerId);
                        ps.setTimestamp(6, createdAt);
                        ps.setTimestamp(7, expiresAt);
                        ps.executeUpdate();
                    }
                });
            }
        } finally {
            ds.destroy();
        }
    }

    @Test
    void upgradingFromV3MarksPreExistingPendingRowsForLockBackfill() throws Exception {
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("invitation_upgrade_v3");
        try {
            Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration", "classpath:db/vendor/h2")
                    .target("3")
                    .load()
                    .migrate();

            UUID existingId = UUID.randomUUID();
            Timestamp createdAt = Timestamp.from(Instant.parse("2027-05-01T08:00:00Z"));
            Timestamp expiresAt = Timestamp.from(Instant.parse("2027-05-02T08:00:00Z"));
            try (Connection conn = ds.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO invitations (id, organisation_id, facility_id, booking_id, carer_id, status, offered_hourly_rate, expires_at, invited_by, created_at) " +
                         "VALUES (?, ?, ?, ?, ?, 'PENDING', 40.00, ?, 'fm-sub-1', ?)")) {
                ps.setObject(1, existingId);
                ps.setObject(2, UUID.randomUUID());
                ps.setObject(3, UUID.randomUUID());
                ps.setObject(4, UUID.randomUUID());
                ps.setObject(5, UUID.randomUUID());
                ps.setTimestamp(6, expiresAt);
                ps.setTimestamp(7, createdAt);
                assertEquals(1, ps.executeUpdate());
            }

            MigrateResult upgrade = Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration", "classpath:db/vendor/h2")
                    .load()
                    .migrate();
            assertTrue(upgrade.success);
            assertEquals("5", upgrade.targetSchemaVersion);

            try (Connection conn = ds.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT status, lock_synced, lock_release_pending, shift_terms_version FROM invitations WHERE id = ?")) {
                ps.setObject(1, existingId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("PENDING", rs.getString("status"));
                    assertFalse(rs.getBoolean("lock_synced"));
                    assertFalse(rs.getBoolean("lock_release_pending"));
                    assertNull(rs.getObject("shift_terms_version"));
                }
            }
        } finally {
            ds.destroy();
        }
    }
}
