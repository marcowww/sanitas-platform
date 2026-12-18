-- Add assignment token on bookings and durable idempotency records for safe retries
-- and tokenized compensation (RM-13 / #10).
ALTER TABLE bookings
    ADD COLUMN assignment_token VARCHAR(128);

CREATE TABLE booking_idempotency_records (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    operation VARCHAR(32) NOT NULL,
    booking_id UUID NOT NULL,
    carer_id UUID,
    request_fingerprint VARCHAR(256) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_booking_idempotency_booking_id
    ON booking_idempotency_records (booking_id);
