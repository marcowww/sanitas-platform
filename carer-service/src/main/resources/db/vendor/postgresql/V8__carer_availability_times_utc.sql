-- Migrate availability block start_time/end_time to UTC TIMESTAMPTZ and update GiST exclusion constraint to tstzrange (#29 / RM-21)
ALTER TABLE carer_availability_blocks
    DROP CONSTRAINT IF EXISTS excl_carer_availability_blocks_no_overlap;

ALTER TABLE carer_availability_blocks
    ALTER COLUMN start_time TYPE TIMESTAMP WITH TIME ZONE USING start_time AT TIME ZONE 'UTC',
    ALTER COLUMN end_time TYPE TIMESTAMP WITH TIME ZONE USING end_time AT TIME ZONE 'UTC';

ALTER TABLE carer_availability_blocks
    ADD CONSTRAINT excl_carer_availability_blocks_no_overlap
        EXCLUDE USING gist (
            carer_id WITH =,
            tstzrange(start_time, end_time, '[)') WITH &&
        );
