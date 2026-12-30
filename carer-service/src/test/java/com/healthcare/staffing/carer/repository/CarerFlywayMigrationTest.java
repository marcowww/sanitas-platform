package com.healthcare.staffing.carer.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CarerFlywayMigrationTest {

    private static SingleConnectionDataSource newIsolatedH2PostgresDataSource(String name) {
        String url = "jdbc:h2:mem:" + name + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        return new SingleConnectionDataSource(url, "sa", "", true);
    }

    @Test
    void freshDatabaseAppliesAllMigrationsAndEnforcesConstraints() throws Exception {
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("carer_fresh");
        try {

        MigrateResult result = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration", "classpath:db/vendor/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertTrue(result.success);
        assertEquals(8, result.migrationsExecuted);
        assertEquals("9", result.targetSchemaVersion);

        UUID carerId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Timestamp start = Timestamp.valueOf(LocalDateTime.of(2027, 5, 2, 8, 0));
        Timestamp end = Timestamp.valueOf(LocalDateTime.of(2027, 5, 2, 16, 0));

        try (Connection conn = ds.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carers (id, organisation_id, first_name, last_name, email, phone, location, grade, visa_status, max_travel_distance, status, created_at, created_by) " +
                    "VALUES (?, ?, 'Synthetic', 'Nurse', 'nurse1@example.test', '+440000000001', 'London', 'RN', 'CITIZEN', 30, 'ACTIVE', ?, 'admin-sub-1')")) {
                ps.setObject(1, carerId);
                ps.setObject(2, orgId);
                ps.setTimestamp(3, start);
                assertEquals(1, ps.executeUpdate());
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT organisation_id, created_by, version FROM carers WHERE id = ?")) {
                ps.setObject(1, carerId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(orgId, rs.getObject("organisation_id", UUID.class));
                    assertEquals("admin-sub-1", rs.getString("created_by"));
                    assertEquals(0L, rs.getLong("version"));
                }
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, 'synthetic-orchestrator', ?)")) {
                ps.setObject(1, UUID.randomUUID());
                ps.setObject(2, carerId);
                ps.setObject(3, bookingId);
                ps.setTimestamp(4, start);
                ps.setTimestamp(5, end);
                ps.setTimestamp(6, start);
                assertEquals(1, ps.executeUpdate());
            }

            // Negative check 1: duplicate (carer_id, booking_id) fails uk_carer_availability_blocks_carer_booking
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'synthetic-orchestrator', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, carerId);
                    ps.setObject(3, bookingId);
                    ps.setTimestamp(4, Timestamp.valueOf(LocalDateTime.of(2027, 5, 3, 8, 0)));
                    ps.setTimestamp(5, Timestamp.valueOf(LocalDateTime.of(2027, 5, 3, 16, 0)));
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 2: unknown carer_id fails fk_carer_availability_blocks_carer
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'synthetic-orchestrator', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, UUID.randomUUID());
                    ps.setObject(3, UUID.randomUUID());
                    ps.setTimestamp(4, start);
                    ps.setTimestamp(5, end);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 3: end_time <= start_time fails chk_carer_availability_blocks_time_range
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'synthetic-orchestrator', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, carerId);
                    ps.setObject(3, UUID.randomUUID());
                    ps.setTimestamp(4, end);
                    ps.setTimestamp(5, start);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 4: negative max_travel_distance fails chk_carers_max_travel_distance
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carers (id, organisation_id, first_name, last_name, email, phone, location, grade, visa_status, max_travel_distance, status, created_at, created_by) " +
                        "VALUES (?, ?, 'Synthetic', 'BadDist', 'baddist@example.test', '+440000000002', 'London', 'RN', 'CITIZEN', -1, 'ACTIVE', ?, 'admin-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setTimestamp(3, start);
                    ps.executeUpdate();
                }
            });

            // Verify V5 carer_idempotency_records table exists and enforces primary key uniqueness
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carer_idempotency_records (idempotency_key, operation, carer_id, booking_id, request_fingerprint, created_at) " +
                    "VALUES (?, 'BLOCK', ?, ?, 'BLOCK:fp', ?)")) {
                ps.setString(1, "idem-key-v5-fresh");
                ps.setObject(2, carerId);
                ps.setObject(3, bookingId);
                ps.setTimestamp(4, start);
                assertEquals(1, ps.executeUpdate());
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT operation, carer_id, booking_id, request_fingerprint FROM carer_idempotency_records WHERE idempotency_key = ?")) {
                ps.setString(1, "idem-key-v5-fresh");
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("BLOCK", rs.getString("operation"));
                    assertEquals(carerId, rs.getObject("carer_id", UUID.class));
                    assertEquals(bookingId, rs.getObject("booking_id", UUID.class));
                    assertEquals("BLOCK:fp", rs.getString("request_fingerprint"));
                }
            }

            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carer_idempotency_records (idempotency_key, operation, carer_id, booking_id, request_fingerprint, created_at) " +
                        "VALUES (?, 'BLOCK', ?, ?, 'BLOCK:fp-dup', ?)")) {
                    ps.setString(1, "idem-key-v5-fresh");
                    ps.setObject(2, carerId);
                    ps.setObject(3, bookingId);
                    ps.setTimestamp(4, start);
                    ps.executeUpdate();
                }
            });
        }
        } finally {
            ds.destroy();
        }
    }

    @Test
    void existingPreFlywaySchemaMigratesWithoutDataLoss() throws Exception {
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("carer_legacy");
        try {

        UUID carerId = UUID.randomUUID();
        UUID blockId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Timestamp start = Timestamp.valueOf(LocalDateTime.of(2027, 7, 1, 9, 0));
        Timestamp end = Timestamp.valueOf(LocalDateTime.of(2027, 7, 1, 17, 0));

        // 1. Simulate a pre-existing Hibernate ddl-auto=update schema with live carer, qualification, and block rows
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE carers (
                        id UUID PRIMARY KEY,
                        first_name VARCHAR(255),
                        last_name VARCHAR(255),
                        email VARCHAR(255) UNIQUE,
                        phone VARCHAR(255),
                        location VARCHAR(255),
                        grade VARCHAR(255),
                        visa_status VARCHAR(255),
                        max_travel_distance INTEGER,
                        status VARCHAR(255),
                        created_at TIMESTAMP,
                        updated_at TIMESTAMP
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE carer_qualifications (
                        carer_id UUID NOT NULL,
                        qualification VARCHAR(255),
                        FOREIGN KEY (carer_id) REFERENCES carers (id)
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE carer_availability_blocks (
                        id UUID PRIMARY KEY,
                        carer_id UUID,
                        booking_id UUID,
                        start_time TIMESTAMP,
                        end_time TIMESTAMP,
                        blocked_by VARCHAR(255),
                        created_at TIMESTAMP
                    )
                    """);

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carers (id, first_name, last_name, email, phone, location, grade, visa_status, max_travel_distance, status, created_at) " +
                    "VALUES (?, 'Synthetic', 'Legacy', 'legacy@example.test', '+440000000099', 'Bristol', 'RN', 'CITIZEN', 45, 'ACTIVE', ?)")) {
                ps.setObject(1, carerId);
                ps.setTimestamp(2, start);
                ps.executeUpdate();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carer_qualifications (carer_id, qualification) VALUES (?, 'BLS')")) {
                ps.setObject(1, carerId);
                ps.executeUpdate();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, 'legacy-admin', ?)")) {
                ps.setObject(1, blockId);
                ps.setObject(2, carerId);
                ps.setObject(3, bookingId);
                ps.setTimestamp(4, start);
                ps.setTimestamp(5, end);
                ps.setTimestamp(6, start);
                ps.executeUpdate();
            }
        }

        // 2. Migrate via Flyway baseline-on-migrate=true (baseline-version=1)
        MigrateResult migrateResult = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration", "classpath:db/vendor/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertTrue(migrateResult.success);
        assertEquals(7, migrateResult.migrationsExecuted, "Expected V1 baselined and V2+V3+V5+V6+V7+V8+V9 executed");
        assertEquals("9", migrateResult.targetSchemaVersion);

        // 3. Verify existing carer, qualification, and availability-block data survived intact
        try (Connection conn = ds.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT organisation_id, created_by, email, location, max_travel_distance, version FROM carers WHERE id = ?")) {
                ps.setObject(1, carerId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(new UUID(0L, 0L), rs.getObject("organisation_id", UUID.class));
                    assertEquals("SYSTEM:legacy", rs.getString("created_by"));
                    assertEquals("legacy@example.test", rs.getString("email"));
                    assertEquals("Bristol", rs.getString("location"));
                    assertEquals(45, rs.getInt("max_travel_distance"));
                    assertEquals(0L, rs.getLong("version"));
                }
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT qualification FROM carer_qualifications WHERE carer_id = ?")) {
                ps.setObject(1, carerId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("BLS", rs.getString("qualification"));
                }
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT booking_id, blocked_by FROM carer_availability_blocks WHERE id = ?")) {
                ps.setObject(1, blockId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(bookingId, rs.getObject("booking_id", UUID.class));
                    assertEquals("legacy-admin", rs.getString("blocked_by"));
                }
            }

            // 4. Confirm V2 unique (carer_id, booking_id) constraint now rejects duplicate block for existing row
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO carer_availability_blocks (id, carer_id, booking_id, start_time, end_time, blocked_by, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, 'duplicate-attempt', ?)")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, carerId);
                    ps.setObject(3, bookingId);
                    ps.setTimestamp(4, Timestamp.valueOf(LocalDateTime.of(2027, 7, 2, 9, 0)));
                    ps.setTimestamp(5, Timestamp.valueOf(LocalDateTime.of(2027, 7, 2, 17, 0)));
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // 5. Confirm V5 carer_idempotency_records table was created on the migrated legacy schema
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO carer_idempotency_records (idempotency_key, operation, carer_id, booking_id, request_fingerprint, created_at) " +
                    "VALUES (?, 'UNBLOCK', ?, ?, 'UNBLOCK:fp', ?)")) {
                ps.setString(1, "idem-key-v5-legacy");
                ps.setObject(2, carerId);
                ps.setObject(3, bookingId);
                ps.setTimestamp(4, start);
                assertEquals(1, ps.executeUpdate());
            }
        }
        } finally {
            ds.destroy();
        }
    }
}
