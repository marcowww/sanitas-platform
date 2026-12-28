package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;

/**
 * Stateless WGS84 coordinate validation and bird's-flight (Haversine) distance helpers (RM-26 / #54).
 * Uses miles internally for the UK-first pilot; distance fields explicitly name their unit.
 */
public final class GeoCoordinates {

    /** Mean Earth radius in statute miles (WGS84). */
    public static final double EARTH_RADIUS_MILES = 3958.7613;

    private GeoCoordinates() {
    }

    /**
     * Validates that optional latitude and longitude are either both null or both valid WGS84 numbers.
     */
    public static void validateOptionalPair(Double latitude, Double longitude) {
        if (latitude == null && longitude == null) {
            return;
        }
        if (latitude == null || longitude == null) {
            throw new DomainValidationException("latitude and longitude must either both be provided or both be omitted");
        }
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new DomainValidationException("latitude must be between -90.0 and 90.0");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new DomainValidationException("longitude must be between -180.0 and 180.0");
        }
    }

    /**
     * Returns true when both coordinates are non-null, finite, and within valid WGS84 bounds.
     */
    public static boolean isValidPair(Double latitude, Double longitude) {
        return latitude != null
                && longitude != null
                && Double.isFinite(latitude)
                && Double.isFinite(longitude)
                && latitude >= -90.0 && latitude <= 90.0
                && longitude >= -180.0 && longitude <= 180.0;
    }

    /**
     * Rounds a coordinate to 2 decimal places (~0.5–0.7 mile precision) for PII-minimised
     * Kafka events and Redis projections so exact carer home addresses are never replicated
     * outside {@code carer_db} (PF-35 / #61, RM-15 / #53, RM-26 / #54).
     */
    public static Double roundCoarse(Double coordinate) {
        if (coordinate == null) {
            return null;
        }
        return Math.round(coordinate * 100.0) / 100.0;
    }

    /**
     * Computes great-circle (bird's-flight) Haversine distance in statute miles, rounded to 2 decimal places.
     */
    public static double haversineMiles(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);

        double sinLat = Math.sin(dLat / 2.0);
        double sinLon = Math.sin(dLon / 2.0);
        double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLon * sinLon;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        double rawMiles = EARTH_RADIUS_MILES * c;
        return Math.round(rawMiles * 100.0) / 100.0;
    }
}
