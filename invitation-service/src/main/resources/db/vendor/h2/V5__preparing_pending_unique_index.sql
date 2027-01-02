-- H2 does not support partial unique indexes; idx_invitations_booking_carer_status covers lookups
-- while PostgreSQL enforces uniqueness on status IN ('PREPARING', 'PENDING') via db/vendor/postgresql/V5.
CREATE INDEX IF NOT EXISTS idx_invitations_booking_carer_status
    ON invitations (booking_id, carer_id, status);
