-- Shift details as offered, so a carer's inbox can show what they were invited to (#39).
-- Nullable: rows created before this migration have no snapshot.
ALTER TABLE invitations ADD COLUMN shift_start_time TIMESTAMP WITH TIME ZONE;
ALTER TABLE invitations ADD COLUMN shift_end_time TIMESTAMP WITH TIME ZONE;
ALTER TABLE invitations ADD COLUMN shift_location VARCHAR(255);
