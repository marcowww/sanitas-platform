-- Add optimistic locking version column for concurrent booking mutation safety (RM-09 / #7).
ALTER TABLE bookings
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
