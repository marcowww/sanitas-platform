-- Support PREPARING/ABORTED internal states, shift terms version tracking, and booking-service lock lifecycle (#80).
-- Pre-existing PENDING invitations start with lock_synced = FALSE so startup/scheduled backfill locks them.

ALTER TABLE invitations DROP CONSTRAINT chk_invitations_status;
ALTER TABLE invitations ADD CONSTRAINT chk_invitations_status
    CHECK (status IN ('PREPARING', 'PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'WITHDRAWN', 'SUPERSEDED', 'ABORTED'));

ALTER TABLE invitations ADD COLUMN shift_terms_version BIGINT;
ALTER TABLE invitations ADD COLUMN lock_synced BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE invitations ADD COLUMN lock_release_pending BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX IF NOT EXISTS idx_invitations_status_created_at
    ON invitations (status, created_at);

CREATE INDEX IF NOT EXISTS idx_invitations_lock_release_pending
    ON invitations (lock_release_pending);

CREATE INDEX IF NOT EXISTS idx_invitations_pending_lock_synced
    ON invitations (status, lock_synced, expires_at);
