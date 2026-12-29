-- Migrate availability block start_time/end_time to TIMESTAMP WITH TIME ZONE (H2 test mirror of PG V8, #29 / RM-21)
ALTER TABLE carer_availability_blocks ALTER COLUMN start_time SET DATA TYPE TIMESTAMP WITH TIME ZONE;
ALTER TABLE carer_availability_blocks ALTER COLUMN end_time SET DATA TYPE TIMESTAMP WITH TIME ZONE;
