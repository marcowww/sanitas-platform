-- Baseline schema for invitation-service (invitation_db, Phase 2 / ADR-0001).
-- All timestamps use UTC TIMESTAMPTZ (TIMESTAMP WITH TIME ZONE).

CREATE TABLE IF NOT EXISTS invitations (
    id UUID PRIMARY KEY,
    organisation_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    booking_id UUID NOT NULL,
    carer_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    offered_hourly_rate NUMERIC(10, 2) NOT NULL,
    message VARCHAR(1000),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    responded_at TIMESTAMP WITH TIME ZONE,
    response_reason VARCHAR(500),
    invited_by VARCHAR(255) NOT NULL,
    updated_by VARCHAR(255),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_invitations_status
        CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'WITHDRAWN', 'SUPERSEDED')),
    CONSTRAINT chk_invitations_offered_hourly_rate_positive
        CHECK (offered_hourly_rate > 0),
    CONSTRAINT chk_invitations_expiry_after_create
        CHECK (expires_at > created_at)
);

CREATE TABLE IF NOT EXISTS invitation_soft_exclusion_reasons (
    invitation_id UUID NOT NULL,
    reason VARCHAR(64) NOT NULL,
    CONSTRAINT fk_invitation_soft_reasons_invitation
        FOREIGN KEY (invitation_id) REFERENCES invitations (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS invitation_idempotency_records (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    operation VARCHAR(32) NOT NULL,
    invitation_id UUID NOT NULL,
    request_fingerprint VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_invitations_booking_status
    ON invitations (booking_id, status);

CREATE INDEX IF NOT EXISTS idx_invitations_carer_status
    ON invitations (carer_id, status);

CREATE INDEX IF NOT EXISTS idx_invitations_org_facility
    ON invitations (organisation_id, facility_id);

CREATE INDEX IF NOT EXISTS idx_invitations_pending_expiry
    ON invitations (status, expires_at);

CREATE INDEX IF NOT EXISTS idx_invitation_soft_reasons_invitation_id
    ON invitation_soft_exclusion_reasons (invitation_id);

CREATE INDEX IF NOT EXISTS idx_invitation_idempotency_invitation_id
    ON invitation_idempotency_records (invitation_id);
