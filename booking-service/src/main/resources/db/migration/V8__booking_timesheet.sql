-- Worked hours and facility confirmation for single-shift bookings (#57 / PF-29).
-- Existing rows keep timesheet_status = 'NONE', including bookings completed before this migration.
ALTER TABLE bookings ADD COLUMN timesheet_status VARCHAR(16) NOT NULL DEFAULT 'NONE';
ALTER TABLE bookings ADD COLUMN actual_start_time TIMESTAMP WITH TIME ZONE;
ALTER TABLE bookings ADD COLUMN actual_end_time TIMESTAMP WITH TIME ZONE;
ALTER TABLE bookings ADD COLUMN break_minutes INTEGER;
ALTER TABLE bookings ADD COLUMN worked_hours NUMERIC(6, 2);
ALTER TABLE bookings ADD COLUMN timesheet_notes VARCHAR(500);
ALTER TABLE bookings ADD COLUMN timesheet_adjustment_reason VARCHAR(500);
ALTER TABLE bookings ADD COLUMN timesheet_submitted_by VARCHAR(255);
ALTER TABLE bookings ADD COLUMN timesheet_submitted_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE bookings ADD COLUMN timesheet_confirmed_by VARCHAR(255);
ALTER TABLE bookings ADD COLUMN timesheet_confirmed_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE bookings ADD CONSTRAINT chk_bookings_timesheet_status
    CHECK (timesheet_status IN ('NONE', 'SUBMITTED', 'CONFIRMED'));

ALTER TABLE bookings ADD CONSTRAINT chk_bookings_timesheet_values
    CHECK (timesheet_status = 'NONE'
        OR (actual_start_time IS NOT NULL
            AND actual_end_time IS NOT NULL
            AND actual_end_time > actual_start_time
            AND break_minutes IS NOT NULL
            AND break_minutes >= 0
            AND worked_hours IS NOT NULL
            AND worked_hours >= 0));
