-- Migrate shift start_time/end_time from zone-less TIMESTAMP to UTC TIMESTAMPTZ (#29 / RM-21)
ALTER TABLE bookings
    ALTER COLUMN start_time TYPE TIMESTAMP WITH TIME ZONE USING start_time AT TIME ZONE 'UTC',
    ALTER COLUMN end_time TYPE TIMESTAMP WITH TIME ZONE USING end_time AT TIME ZONE 'UTC';
