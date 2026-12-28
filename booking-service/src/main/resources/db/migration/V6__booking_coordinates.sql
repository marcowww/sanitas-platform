-- Optional WGS84 coordinates for bird's-flight (Haversine) distance evaluation (RM-26 / #54)
ALTER TABLE bookings ADD COLUMN latitude DOUBLE PRECISION;
ALTER TABLE bookings ADD COLUMN longitude DOUBLE PRECISION;

ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_latitude CHECK (latitude IS NULL OR (latitude >= -90.0 AND latitude <= 90.0));
ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_longitude CHECK (longitude IS NULL OR (longitude >= -180.0 AND longitude <= 180.0));
ALTER TABLE bookings
    ADD CONSTRAINT chk_bookings_coordinates_pair CHECK (
        (latitude IS NULL AND longitude IS NULL)
        OR (latitude IS NOT NULL AND longitude IS NOT NULL)
    );
