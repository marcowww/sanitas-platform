-- Baseline schema matching the pre-Flyway booking-service JPA entities.
-- Fresh databases execute V1 followed by V2; pre-existing Hibernate ddl-auto
-- databases baseline at version 1 (spring.flyway.baseline-version=1) and apply V2+.

CREATE TABLE bookings (
    id UUID NOT NULL,
    facility_id UUID NOT NULL,
    shift_type VARCHAR(255) NOT NULL,
    start_time TIMESTAMP NOT NULL,
    end_time TIMESTAMP NOT NULL,
    grade VARCHAR(255) NOT NULL,
    hourly_rate NUMERIC(38, 2) NOT NULL,
    location VARCHAR(255) NOT NULL,
    special_requirements VARCHAR(255),
    assigned_carer_id UUID,
    status VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP,
    CONSTRAINT pk_bookings PRIMARY KEY (id)
);

CREATE TABLE booking_qualifications (
    booking_id UUID NOT NULL,
    qualification VARCHAR(255) NOT NULL,
    CONSTRAINT fk_booking_qualifications_booking
        FOREIGN KEY (booking_id) REFERENCES bookings (id) ON DELETE CASCADE
);
