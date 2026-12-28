package com.healthcare.staffing.shared.projection;

import java.util.UUID;

/**
 * Shared Redis key naming contract between {@code view-maintenance-service} (writer) and
 * {@code read-api-service} (reader) (RM-04 / #18, RM-08 / #6, RM-22 / #35).
 *
 * <ul>
 *   <li>{@code CarerData:{carerId}} — String JSON of {@code CarerProjection} (no TTL; removed on {@code CarerDeleted})</li>
 *   <li>{@code BookingData:{bookingId}} — String JSON of {@code BookingProjection} (no TTL; removed on cancel/complete)</li>
 *   <li>{@code AvailableShiftsPerCarer:{carerId}} — Redis Hash ({@code bookingId -> JSON(EligibleShiftDto)}, no TTL)</li>
 *   <li>{@code EligibleCarersPerShift:{bookingId}} — Redis Hash ({@code carerId -> JSON(EligibleCarerDto)}, no TTL)</li>
 *   <li>{@code Index:Carers} / {@code Index:Bookings} — Redis Sets of active entity UUIDs (replaces blocking {@code KEYS *})</li>
 *   <li>{@code DeletedCarer:{carerId}} — Tombstone marker blocking stale concurrent resurrection after erasure</li>
 * </ul>
 */
public final class ProjectionRedisKeys {

    public static final String AVAILABLE_SHIFTS_PREFIX = "AvailableShiftsPerCarer:";
    public static final String ELIGIBLE_CARERS_PREFIX = "EligibleCarersPerShift:";
    public static final String CARER_DATA_PREFIX = "CarerData:";
    public static final String BOOKING_DATA_PREFIX = "BookingData:";
    public static final String DELETED_CARER_PREFIX = "DeletedCarer:";
    public static final String CARER_INDEX_KEY = "Index:Carers";
    public static final String BOOKING_INDEX_KEY = "Index:Bookings";

    private ProjectionRedisKeys() {
    }

    public static String availableShiftsForCarer(UUID carerId) {
        return AVAILABLE_SHIFTS_PREFIX + carerId;
    }

    public static String eligibleCarersForShift(UUID bookingId) {
        return ELIGIBLE_CARERS_PREFIX + bookingId;
    }

    public static String carerData(UUID carerId) {
        return CARER_DATA_PREFIX + carerId;
    }

    public static String bookingData(UUID bookingId) {
        return BOOKING_DATA_PREFIX + bookingId;
    }

    public static String deletedCarer(UUID carerId) {
        return DELETED_CARER_PREFIX + carerId;
    }
}
