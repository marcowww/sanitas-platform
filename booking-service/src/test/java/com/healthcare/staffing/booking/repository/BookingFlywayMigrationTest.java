package com.healthcare.staffing.booking.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BookingFlywayMigrationTest {

    private static SingleConnectionDataSource newIsolatedH2PostgresDataSource(String name) {
        String url = "jdbc:h2:mem:" + name + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        return new SingleConnectionDataSource(url, "sa", "", true);
    }

    @Test
    void freshDatabaseAppliesAllMigrationsAndEnforcesConstraints() throws Exception {
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("booking_fresh");
        try {

        MigrateResult result = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration", "classpath:db/vendor/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertTrue(result.success);
        assertEquals(9, result.migrationsExecuted);
        assertEquals("9", result.targetSchemaVersion);

        UUID bookingId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        Timestamp start = Timestamp.valueOf(LocalDateTime.of(2027, 5, 1, 8, 0));
        Timestamp end = Timestamp.valueOf(LocalDateTime.of(2027, 5, 1, 16, 0));

        try (Connection conn = ds.getConnection()) {
            // Valid OPEN booking succeeds and defaults optimistic locking version to 0
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, status, created_at, created_by) " +
                    "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', 35.00, 'London', 'OPEN', ?, 'user-sub-1')")) {
                ps.setObject(1, bookingId);
                ps.setObject(2, orgId);
                ps.setObject(3, facilityId);
                ps.setTimestamp(4, start);
                ps.setTimestamp(5, end);
                ps.setTimestamp(6, start);
                assertEquals(1, ps.executeUpdate());
            }

            try (PreparedStatement ps = conn.prepareStatement("SELECT organisation_id, created_by, version, assignment_token FROM bookings WHERE id = ?")) {
                ps.setObject(1, bookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(orgId, rs.getObject("organisation_id", UUID.class));
                    assertEquals("user-sub-1", rs.getString("created_by"));
                    assertEquals(0L, rs.getLong("version"));
                    assertNull(rs.getString("assignment_token"));
                }
            }

            // V8: existing and new rows start without a timesheet, and a recorded one must be complete
            try (PreparedStatement ps = conn.prepareStatement("SELECT timesheet_status FROM bookings WHERE id = ?")) {
                ps.setObject(1, bookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("NONE", rs.getString("timesheet_status"));
                }
            }
            for (String invalid : new String[] {
                    "timesheet_status = 'SUBMITTED'",
                    "timesheet_status = 'PAID'",
                    "timesheet_status = 'SUBMITTED', actual_start_time = end_time, actual_end_time = start_time, "
                            + "break_minutes = 0, worked_hours = 0"}) {
                assertThrows(java.sql.SQLException.class, () -> {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE bookings SET " + invalid + " WHERE id = ?")) {
                        ps.setObject(1, bookingId);
                        ps.executeUpdate();
                    }
                }, invalid);
            }

            // V4 idempotency table exists and enforces primary key uniqueness
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO booking_idempotency_records (idempotency_key, operation, booking_id, carer_id, request_fingerprint, created_at) " +
                    "VALUES ('idem-key-1', 'BOOK', ?, NULL, 'BOOK:fp', ?)")) {
                ps.setObject(1, bookingId);
                ps.setTimestamp(2, start);
                assertEquals(1, ps.executeUpdate());
            }

            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO booking_idempotency_records (idempotency_key, operation, booking_id, carer_id, request_fingerprint, created_at) " +
                        "VALUES ('idem-key-1', 'BOOK', ?, NULL, 'BOOK:fp', ?)")) {
                    ps.setObject(1, bookingId);
                    ps.setTimestamp(2, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 1: end_time <= start_time fails chk_bookings_time_range
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, status, created_at, created_by) " +
                        "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', 35.00, 'London', 'OPEN', ?, 'user-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setTimestamp(4, end);
                    ps.setTimestamp(5, start);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 2: non-positive hourly_rate fails chk_bookings_hourly_rate_positive
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, status, created_at, created_by) " +
                        "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', 0.00, 'London', 'OPEN', ?, 'user-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setTimestamp(4, start);
                    ps.setTimestamp(5, end);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 3: BOOKED without assigned_carer_id fails chk_bookings_assignment_status
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, assigned_carer_id, status, created_at, created_by) " +
                        "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', 35.00, 'London', NULL, 'BOOKED', ?, 'user-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setTimestamp(4, start);
                    ps.setTimestamp(5, end);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });

            // Negative check 4: invalid status fails chk_bookings_status
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, status, created_at, created_by) " +
                        "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', 35.00, 'London', 'UNKNOWN', ?, 'user-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, orgId);
                    ps.setObject(3, facilityId);
                    ps.setTimestamp(4, start);
                    ps.setTimestamp(5, end);
                    ps.setTimestamp(6, start);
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
        SingleConnectionDataSource ds = newIsolatedH2PostgresDataSource("booking_legacy");
        try {

        UUID openBookingId = UUID.randomUUID();
        UUID bookedBookingId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        UUID assignedCarerId = UUID.randomUUID();
        Timestamp start = Timestamp.valueOf(LocalDateTime.of(2027, 6, 10, 7, 30));
        Timestamp end = Timestamp.valueOf(LocalDateTime.of(2027, 6, 10, 19, 30));

        // 1. Simulate a pre-existing Hibernate ddl-auto=update schema with looser nullable columns and live rows
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE bookings (
                        id UUID PRIMARY KEY,
                        facility_id UUID,
                        shift_type VARCHAR(255),
                        start_time TIMESTAMP,
                        end_time TIMESTAMP,
                        grade VARCHAR(255),
                        hourly_rate NUMERIC(38, 2),
                        location VARCHAR(255),
                        special_requirements VARCHAR(255),
                        assigned_carer_id UUID,
                        status VARCHAR(255),
                        created_at TIMESTAMP,
                        updated_at TIMESTAMP
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE booking_qualifications (
                        booking_id UUID NOT NULL,
                        qualification VARCHAR(255),
                        FOREIGN KEY (booking_id) REFERENCES bookings (id)
                    )
                    """);

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO bookings (id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, special_requirements, assigned_carer_id, status, created_at) " +
                    "VALUES (?, ?, 'DAY', ?, ?, 'RN', 38.75, 'Manchester', 'Synthetic ward', NULL, 'OPEN', ?)")) {
                ps.setObject(1, openBookingId);
                ps.setObject(2, facilityId);
                ps.setTimestamp(3, start);
                ps.setTimestamp(4, end);
                ps.setTimestamp(5, start);
                ps.executeUpdate();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO booking_qualifications (booking_id, qualification) VALUES (?, ?), (?, ?)")) {
                ps.setObject(1, openBookingId);
                ps.setString(2, "BLS");
                ps.setObject(3, openBookingId);
                ps.setString(4, "ACLS");
                ps.executeUpdate();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO bookings (id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, assigned_carer_id, status, created_at) " +
                    "VALUES (?, ?, 'NIGHT', ?, ?, 'HCA', 22.50, 'Leeds', ?, 'BOOKED', ?)")) {
                ps.setObject(1, bookedBookingId);
                ps.setObject(2, facilityId);
                ps.setTimestamp(3, start);
                ps.setTimestamp(4, end);
                ps.setObject(5, assignedCarerId);
                ps.setTimestamp(6, start);
                ps.executeUpdate();
            }
        }

        // 2. Run Flyway with baseline-on-migrate=true and baseline-version=1
        MigrateResult migrateResult = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration", "classpath:db/vendor/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertTrue(migrateResult.success);
        assertEquals(8, migrateResult.migrationsExecuted, "Expected V1 baselined and V2-V9 executed");
        assertEquals("9", migrateResult.targetSchemaVersion);

        // 3. Verify zero data loss across pre-existing bookings and qualifications (and V5 legacy backfill)
        try (Connection conn = ds.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT organisation_id, created_by, hourly_rate, location, status, version, assignment_token, terms_version, open_to_carers, open_mark_unsent FROM bookings WHERE id = ?")) {
                ps.setObject(1, openBookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(new UUID(0L, 0L), rs.getObject("organisation_id", UUID.class));
                    assertEquals("SYSTEM:legacy", rs.getString("created_by"));
                    assertEquals(new BigDecimal("38.75"), rs.getBigDecimal("hourly_rate"));
                    assertEquals("Manchester", rs.getString("location"));
                    assertEquals("OPEN", rs.getString("status"));
                    assertEquals(0L, rs.getLong("version"));
                    assertNull(rs.getString("assignment_token"));
                    assertEquals(0L, rs.getLong("terms_version"));
                    assertTrue(rs.getBoolean("open_to_carers"));
                    assertFalse(rs.getBoolean("open_mark_unsent"));
                }
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO booking_idempotency_records (idempotency_key, operation, booking_id, carer_id, request_fingerprint, created_at) " +
                    "VALUES ('legacy-idem-1', 'BOOK', ?, ?, 'BOOK:legacy', ?)")) {
                ps.setObject(1, bookedBookingId);
                ps.setObject(2, assignedCarerId);
                ps.setTimestamp(3, start);
                assertEquals(1, ps.executeUpdate());
            }

            List<String> quals = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT qualification FROM booking_qualifications WHERE booking_id = ? ORDER BY qualification")) {
                ps.setObject(1, openBookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        quals.add(rs.getString(1));
                    }
                }
            }
            assertEquals(List.of("ACLS", "BLS"), quals);

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT assigned_carer_id, status FROM bookings WHERE id = ?")) {
                ps.setObject(1, bookedBookingId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(assignedCarerId, rs.getObject("assigned_carer_id", UUID.class));
                    assertEquals("BOOKED", rs.getString("status"));
                }
            }

            // 4. Confirm V2 constraints are now active on the migrated legacy database
            assertThrows(SQLException.class, () -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bookings (id, organisation_id, facility_id, shift_type, start_time, end_time, grade, hourly_rate, location, status, created_at, created_by) " +
                        "VALUES (?, ?, ?, 'DAY', ?, ?, 'RN', -5.00, 'London', 'OPEN', ?, 'user-sub-1')")) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, UUID.randomUUID());
                    ps.setObject(3, facilityId);
                    ps.setTimestamp(4, start);
                    ps.setTimestamp(5, end);
                    ps.setTimestamp(6, start);
                    ps.executeUpdate();
                }
            });
        }
        } finally {
            ds.destroy();
        }
    }
}
