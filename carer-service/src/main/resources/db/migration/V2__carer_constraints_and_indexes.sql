-- Enforce NOT NULL invariants, referential integrity, unique (carer_id, booking_id),
-- check constraints, and query indexes on carer-service tables. Runs on both fresh
-- schemas (after V1) and baselined pre-Flyway schemas without data loss.

ALTER TABLE carers ALTER COLUMN first_name SET NOT NULL;
ALTER TABLE carers ALTER COLUMN last_name SET NOT NULL;
ALTER TABLE carers ALTER COLUMN email SET NOT NULL;
ALTER TABLE carers ALTER COLUMN phone SET NOT NULL;
ALTER TABLE carers ALTER COLUMN location SET NOT NULL;
ALTER TABLE carers ALTER COLUMN grade SET NOT NULL;
ALTER TABLE carers ALTER COLUMN visa_status SET NOT NULL;
ALTER TABLE carers ALTER COLUMN status SET NOT NULL;
ALTER TABLE carers ALTER COLUMN created_at SET NOT NULL;

ALTER TABLE carer_qualifications ALTER COLUMN carer_id SET NOT NULL;
ALTER TABLE carer_qualifications ALTER COLUMN qualification SET NOT NULL;

ALTER TABLE carer_availability_blocks ALTER COLUMN carer_id SET NOT NULL;
ALTER TABLE carer_availability_blocks ALTER COLUMN booking_id SET NOT NULL;
ALTER TABLE carer_availability_blocks ALTER COLUMN start_time SET NOT NULL;
ALTER TABLE carer_availability_blocks ALTER COLUMN end_time SET NOT NULL;
ALTER TABLE carer_availability_blocks ALTER COLUMN blocked_by SET NOT NULL;
ALTER TABLE carer_availability_blocks ALTER COLUMN created_at SET NOT NULL;

ALTER TABLE carers
    ADD CONSTRAINT chk_carers_status
        CHECK (status IN ('ACTIVE', 'INACTIVE', 'SUSPENDED'));

ALTER TABLE carers
    ADD CONSTRAINT chk_carers_max_travel_distance
        CHECK (max_travel_distance IS NULL OR max_travel_distance >= 0);

ALTER TABLE carer_availability_blocks
    ADD CONSTRAINT fk_carer_availability_blocks_carer
        FOREIGN KEY (carer_id) REFERENCES carers (id) ON DELETE CASCADE;

ALTER TABLE carer_availability_blocks
    ADD CONSTRAINT uk_carer_availability_blocks_carer_booking
        UNIQUE (carer_id, booking_id);

ALTER TABLE carer_availability_blocks
    ADD CONSTRAINT chk_carer_availability_blocks_time_range
        CHECK (end_time > start_time);

CREATE INDEX IF NOT EXISTS idx_carers_status
    ON carers (status);

CREATE INDEX IF NOT EXISTS idx_carers_grade
    ON carers (grade);

CREATE INDEX IF NOT EXISTS idx_carers_location_status
    ON carers (location, status);

CREATE INDEX IF NOT EXISTS idx_carer_qualifications_carer_id
    ON carer_qualifications (carer_id);

CREATE INDEX IF NOT EXISTS idx_carer_qualifications_qualification
    ON carer_qualifications (qualification);

CREATE INDEX IF NOT EXISTS idx_carer_availability_blocks_carer_time
    ON carer_availability_blocks (carer_id, start_time, end_time);

CREATE INDEX IF NOT EXISTS idx_carer_availability_blocks_booking_id
    ON carer_availability_blocks (booking_id);
