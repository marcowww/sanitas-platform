-- Baseline schema matching the pre-Flyway carer-service JPA entities.
-- Fresh databases execute V1 followed by V2; pre-existing Hibernate ddl-auto
-- databases baseline at version 1 (spring.flyway.baseline-version=1) and apply V2+.

CREATE TABLE carers (
    id UUID NOT NULL,
    first_name VARCHAR(255) NOT NULL,
    last_name VARCHAR(255) NOT NULL,
    email VARCHAR(255) NOT NULL,
    phone VARCHAR(255) NOT NULL,
    location VARCHAR(255) NOT NULL,
    grade VARCHAR(255) NOT NULL,
    visa_status VARCHAR(255) NOT NULL,
    max_travel_distance INTEGER,
    status VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP,
    CONSTRAINT pk_carers PRIMARY KEY (id),
    CONSTRAINT uk_carers_email UNIQUE (email)
);

CREATE TABLE carer_qualifications (
    carer_id UUID NOT NULL,
    qualification VARCHAR(255) NOT NULL,
    CONSTRAINT fk_carer_qualifications_carer
        FOREIGN KEY (carer_id) REFERENCES carers (id) ON DELETE CASCADE
);

CREATE TABLE carer_availability_blocks (
    id UUID NOT NULL,
    carer_id UUID NOT NULL,
    booking_id UUID NOT NULL,
    start_time TIMESTAMP NOT NULL,
    end_time TIMESTAMP NOT NULL,
    blocked_by VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_carer_availability_blocks PRIMARY KEY (id)
);
