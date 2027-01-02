-- Enforce at most one active PREPARING or PENDING invitation per (booking_id, carer_id) (#80).
DROP INDEX IF EXISTS uq_invitations_pending_booking_carer;
CREATE UNIQUE INDEX uq_invitations_pending_booking_carer
    ON invitations (booking_id, carer_id)
    WHERE status IN ('PREPARING', 'PENDING');
