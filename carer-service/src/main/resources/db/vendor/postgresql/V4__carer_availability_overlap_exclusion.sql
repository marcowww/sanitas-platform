-- Enforce non-overlapping half-open [start_time, end_time) availability blocks per carer
-- at the PostgreSQL constraint level (RM-10 / #8).
CREATE EXTENSION IF NOT EXISTS btree_gist;

ALTER TABLE carer_availability_blocks
    ADD CONSTRAINT excl_carer_availability_blocks_no_overlap
        EXCLUDE USING gist (
            carer_id WITH =,
            tsrange(start_time, end_time, '[)') WITH &&
        );
