-- Add optimistic locking version column for concurrent carer mutation safety (RM-10 / #8).
ALTER TABLE carers
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
