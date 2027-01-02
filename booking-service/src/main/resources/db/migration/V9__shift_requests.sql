-- Carers taking shifts (#80 / PF-46). Nothing uses this until sanitas.shift-requests.enabled is on.
-- The previous version of the service can run on this schema: every new column has a default.

ALTER TABLE bookings ADD COLUMN terms_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE bookings ADD COLUMN open_to_carers BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE bookings ADD COLUMN open_mark_unsent BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE bookings DROP CONSTRAINT chk_bookings_status;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_status
    CHECK (status IN ('OPEN', 'HELD', 'BOOKED', 'CANCELLED', 'COMPLETED'));

ALTER TABLE bookings DROP CONSTRAINT chk_bookings_assignment_status;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_assignment_status
    CHECK ((status <> 'BOOKED' OR assigned_carer_id IS NOT NULL)
       AND (status NOT IN ('OPEN', 'HELD') OR assigned_carer_id IS NULL));

CREATE TABLE shift_requests (
    id UUID NOT NULL,
    booking_id UUID NOT NULL,
    organisation_id UUID NOT NULL,
    facility_id UUID NOT NULL,
    carer_id UUID NOT NULL,
    way VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL,
    deadline TIMESTAMP WITH TIME ZONE NOT NULL,
    idempotency_key VARCHAR(128),
    -- The shift as it was when the carer asked
    terms_version BIGINT NOT NULL,
    shift_type VARCHAR(255) NOT NULL,
    start_time TIMESTAMP WITH TIME ZONE NOT NULL,
    end_time TIMESTAMP WITH TIME ZONE NOT NULL,
    grade VARCHAR(255) NOT NULL,
    hourly_rate NUMERIC(38, 2) NOT NULL,
    location VARCHAR(255) NOT NULL,
    -- The carer's reserved time in carer-service
    time_state VARCHAR(16) NOT NULL,
    attempt INTEGER NOT NULL,
    reserving_since TIMESTAMP WITH TIME ZONE,
    release_not_before TIMESTAMP WITH TIME ZONE,
    -- How it ended
    ended_terms_version BIGINT,
    ended_at TIMESTAMP WITH TIME ZONE,
    ended_by VARCHAR(255),
    decline_reason VARCHAR(500),
    declined_to_invite BOOLEAN NOT NULL DEFAULT FALSE,
    close_reason VARCHAR(32),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT pk_shift_requests PRIMARY KEY (id),
    CONSTRAINT fk_shift_requests_booking FOREIGN KEY (booking_id) REFERENCES bookings (id) ON DELETE CASCADE,
    CONSTRAINT uq_shift_requests_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT chk_shift_requests_way CHECK (way IN ('HOLD', 'APPLY')),
    CONSTRAINT chk_shift_requests_state
        CHECK (state IN ('WAITING', 'CHOSEN', 'ACCEPTED', 'DECLINED', 'WITHDRAWN', 'EXPIRED', 'CLOSED')),
    CONSTRAINT chk_shift_requests_time_state
        CHECK (time_state IN ('NONE', 'RESERVING', 'RESERVED', 'RELEASING', 'RELEASED')),
    CONSTRAINT chk_shift_requests_ended
        CHECK ((state IN ('WAITING', 'CHOSEN')) = (ended_at IS NULL)),
    CONSTRAINT chk_shift_requests_chosen
        CHECK (state <> 'CHOSEN' OR (way = 'APPLY' AND time_state = 'RESERVING')),
    CONSTRAINT chk_shift_requests_accepted
        CHECK (state <> 'ACCEPTED' OR time_state = 'RESERVED'),
    CONSTRAINT chk_shift_requests_times
        CHECK ((time_state <> 'RESERVING' OR reserving_since IS NOT NULL)
           AND (time_state <> 'RELEASING' OR release_not_before IS NOT NULL)),
    CONSTRAINT chk_shift_requests_declined
        CHECK (state = 'DECLINED' OR (decline_reason IS NULL AND declined_to_invite = FALSE)),
    CONSTRAINT chk_shift_requests_closed
        CHECK ((state = 'CLOSED') = (close_reason IS NOT NULL)),
    CONSTRAINT chk_shift_requests_deadline CHECK (deadline <= start_time),
    CONSTRAINT chk_shift_requests_attempt CHECK (attempt >= 0)
);

CREATE INDEX idx_shift_requests_booking ON shift_requests (booking_id, state);
CREATE INDEX idx_shift_requests_carer ON shift_requests (carer_id, state);
CREATE INDEX idx_shift_requests_facility ON shift_requests (organisation_id, facility_id, state);
CREATE INDEX idx_shift_requests_deadline ON shift_requests (state, deadline);
CREATE INDEX idx_shift_requests_time ON shift_requests (time_state, release_not_before);

-- One row per carer, only there to be locked while that carer's waiting requests are counted
CREATE TABLE shift_request_carers (
    carer_id UUID NOT NULL,
    CONSTRAINT pk_shift_request_carers PRIMARY KEY (carer_id)
);

CREATE TABLE invitation_locks (
    invitation_id UUID NOT NULL,
    booking_id UUID NOT NULL,
    carer_id UUID NOT NULL,
    -- Empty when the release arrived before the lock itself
    expires_at TIMESTAMP WITH TIME ZONE,
    released_at TIMESTAMP WITH TIME ZONE,
    created_by VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT pk_invitation_locks PRIMARY KEY (invitation_id),
    CONSTRAINT fk_invitation_locks_booking FOREIGN KEY (booking_id) REFERENCES bookings (id) ON DELETE CASCADE,
    CONSTRAINT chk_invitation_locks_end CHECK (expires_at IS NOT NULL OR released_at IS NOT NULL)
);

CREATE INDEX idx_invitation_locks_booking ON invitation_locks (booking_id, expires_at);

-- One row with the organisation's defaults (scope_id = organisation_id) and one per care home
-- (scope_id = facility_id). An empty value is inherited.
CREATE TABLE shift_settings (
    organisation_id UUID NOT NULL,
    scope_id UUID NOT NULL,
    way VARCHAR(16),
    hold_minutes INTEGER,
    short_notice_hold_minutes INTEGER,
    application_minutes INTEGER,
    latest_minutes_before_start INTEGER,
    max_applicants_per_shift INTEGER,
    max_waiting_per_carer INTEGER,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT pk_shift_settings PRIMARY KEY (organisation_id, scope_id),
    CONSTRAINT chk_shift_settings_way CHECK (way IN ('HOLD', 'APPLY', 'OFF')),
    CONSTRAINT chk_shift_settings_hold CHECK (hold_minutes BETWEEN 15 AND 2880),
    CONSTRAINT chk_shift_settings_short_hold CHECK (short_notice_hold_minutes BETWEEN 15 AND 720),
    CONSTRAINT chk_shift_settings_application CHECK (application_minutes BETWEEN 60 AND 20160),
    CONSTRAINT chk_shift_settings_latest CHECK (latest_minutes_before_start BETWEEN 15 AND 2880),
    CONSTRAINT chk_shift_settings_applicants CHECK (max_applicants_per_shift BETWEEN 1 AND 50),
    CONSTRAINT chk_shift_settings_waiting
        CHECK (max_waiting_per_carer BETWEEN 1 AND 5
           AND (max_waiting_per_carer IS NULL OR scope_id = organisation_id))
);
