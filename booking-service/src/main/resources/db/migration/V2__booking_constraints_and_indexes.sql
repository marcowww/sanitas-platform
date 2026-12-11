-- Enforce NOT NULL invariants, domain check constraints, and query indexes on
-- booking-service tables. Runs on both fresh schemas (after V1) and baselined
-- pre-Flyway schemas (after Flyway baseline at version 1) without data loss.

ALTER TABLE bookings ALTER COLUMN facility_id SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN shift_type SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN start_time SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN end_time SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN grade SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN hourly_rate SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN location SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN status SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN created_at SET NOT NULL;

ALTER TABLE booking_qualifications ALTER COLUMN booking_id SET NOT NULL;
ALTER TABLE booking_qualifications ALTER COLUMN qualification SET NOT NULL;

ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_status
        CHECK (status IN ('OPEN', 'BOOKED', 'CANCELLED', 'COMPLETED'));

ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_time_range
        CHECK (end_time > start_time);

ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_hourly_rate_positive
        CHECK (hourly_rate > 0);

ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_assignment_status
        CHECK ((status <> 'BOOKED' OR assigned_carer_id IS NOT NULL)
           AND (status <> 'OPEN' OR assigned_carer_id IS NULL));

CREATE INDEX IF NOT EXISTS idx_bookings_status_start_time
    ON bookings (status, start_time);

CREATE INDEX IF NOT EXISTS idx_bookings_facility_status
    ON bookings (facility_id, status);

CREATE INDEX IF NOT EXISTS idx_bookings_assigned_carer_id
    ON bookings (assigned_carer_id);

CREATE INDEX IF NOT EXISTS idx_bookings_start_end_time
    ON bookings (start_time, end_time);

CREATE INDEX IF NOT EXISTS idx_booking_qualifications_booking_id
    ON booking_qualifications (booking_id);

CREATE INDEX IF NOT EXISTS idx_booking_qualifications_qualification
    ON booking_qualifications (qualification);
