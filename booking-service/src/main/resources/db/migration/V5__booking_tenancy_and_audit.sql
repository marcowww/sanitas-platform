-- Add organisation tenancy scoping (PF-33 / #25) and unspoofable audit actor columns (PF-34 / #26).
ALTER TABLE bookings
    ADD COLUMN organisation_id UUID;

ALTER TABLE bookings
    ADD COLUMN created_by VARCHAR(255);

ALTER TABLE bookings
    ADD COLUMN updated_by VARCHAR(255);

ALTER TABLE bookings
    ADD COLUMN booked_by VARCHAR(255);

ALTER TABLE bookings
    ADD COLUMN cancelled_by VARCHAR(255);

ALTER TABLE bookings
    ADD COLUMN completed_by VARCHAR(255);

-- Backfill pre-existing rows with the fail-closed legacy sentinel UUID and legacy actor
-- so Flyway upgrades preserve data without granting any tenant access to unscoped rows.
UPDATE bookings
SET organisation_id = '00000000-0000-0000-0000-000000000000'
WHERE organisation_id IS NULL;

UPDATE bookings
SET created_by = 'SYSTEM:legacy'
WHERE created_by IS NULL;

ALTER TABLE bookings
    ALTER COLUMN organisation_id SET NOT NULL;

ALTER TABLE bookings
    ALTER COLUMN created_by SET NOT NULL;

CREATE INDEX idx_bookings_organisation_facility
    ON bookings (organisation_id, facility_id);
