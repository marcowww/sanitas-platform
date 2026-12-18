-- Add durable idempotency records for safe retries on availability block/unblock (RM-13 / #10).
CREATE TABLE carer_idempotency_records (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    operation VARCHAR(32) NOT NULL,
    carer_id UUID NOT NULL,
    booking_id UUID NOT NULL,
    request_fingerprint VARCHAR(256) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_carer_idempotency_carer_booking
    ON carer_idempotency_records (carer_id, booking_id);
