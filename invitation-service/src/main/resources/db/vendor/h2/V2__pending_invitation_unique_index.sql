-- H2 does not support partial unique indexes; provide a lookup index for H2 test runs
-- while PostgreSQL enforces uniqueness via db/vendor/postgresql/V2__pending_invitation_unique_index.sql.
CREATE INDEX IF NOT EXISTS idx_invitations_booking_carer_status
    ON invitations (booking_id, carer_id, status);
