-- Enforce at most one active PENDING invitation per (booking_id, carer_id) at the database level (Q-06).
CREATE UNIQUE INDEX IF NOT EXISTS uq_invitations_pending_booking_carer
    ON invitations (booking_id, carer_id)
    WHERE status = 'PENDING';
