package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Maintains advisory CQRS projections in Redis using per-entry Redis Hashes and Index Sets
 * rather than whole-list JSON blobs or blocking {@code KEYS *} scans (RM-04 / #18, RM-08 / #6, RM-22 / #35).
 *
 * <p>Source projection entries ({@code CarerData:*}, {@code BookingData:*}) and eligibility hashes
 * ({@code AvailableShiftsPerCarer:*}, {@code EligibleCarersPerShift:*}) have no silent TTL expiry;
 * they persist until explicitly purged by lifecycle/erasure events ({@code BookingCancelled},
 * {@code BookingCompleted}, {@code CarerDeleted}).</p>
 */
@Service
public class ViewProjectionService {

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;

    // Long-lived deleted-carer tombstone so concurrent/replayed booking writes cannot resurrect an erased carer
    private static final Duration DELETED_TOMBSTONE_TTL = Duration.ofDays(30);

    @Autowired
    public ViewProjectionService(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Marks a carer as erased so concurrent projection writers cannot re-introduce their data.
     */
    public void markCarerDeleted(UUID carerId) {
        redisTemplate.opsForValue().set(ProjectionRedisKeys.deletedCarer(carerId), "1", DELETED_TOMBSTONE_TTL);
    }

    /**
     * Returns true if a deleted-carer tombstone is present for {@code carerId}.
     */
    public boolean isCarerDeleted(UUID carerId) {
        return carerId != null
                && redisTemplate.opsForValue().get(ProjectionRedisKeys.deletedCarer(carerId)) != null;
    }

    /**
     * Atomically inserts or updates a single shift entry in {@code AvailableShiftsPerCarer:{carerId}}
     * via Redis {@code HSET}, avoiding whole-list read-modify-write lost updates (RM-04 / #18).
     */
    public void putAvailableShiftForCarer(UUID carerId, EligibleShiftDto shift) {
        if (shift == null || shift.getBookingId() == null) {
            return;
        }
        String key = ProjectionRedisKeys.availableShiftsForCarer(carerId);
        if (isCarerDeleted(carerId)) {
            redisTemplate.delete(key);
            return;
        }
        try {
            String jsonValue = objectMapper.writeValueAsString(shift);
            redisTemplate.opsForHash().put(key, shift.getBookingId().toString(), jsonValue);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize eligible shift for carer: " + carerId, e);
        }
    }

    /**
     * Atomically removes a single shift entry from {@code AvailableShiftsPerCarer:{carerId}} via {@code HDEL}.
     */
    public void removeAvailableShiftForCarer(UUID carerId, UUID bookingId) {
        redisTemplate.opsForHash().delete(
                ProjectionRedisKeys.availableShiftsForCarer(carerId),
                bookingId.toString());
    }

    /**
     * Retrieves a single shift entry from {@code AvailableShiftsPerCarer:{carerId}}, or {@code null} if absent.
     */
    public EligibleShiftDto getAvailableShiftForCarer(UUID carerId, UUID bookingId) {
        Object raw = redisTemplate.opsForHash().get(
                ProjectionRedisKeys.availableShiftsForCarer(carerId),
                bookingId.toString());
        if (!(raw instanceof String jsonValue)) {
            return null;
        }
        try {
            return objectMapper.readValue(jsonValue, EligibleShiftDto.class);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize eligible shift for carer: " + carerId, e);
        }
    }

    /**
     * Atomically inserts or updates a single carer entry in {@code EligibleCarersPerShift:{bookingId}}
     * via Redis {@code HSET}, skipping erased carers (RM-04 / #18, F3).
     */
    public void putEligibleCarerForShift(UUID bookingId, EligibleCarerDto carer) {
        if (carer == null || carer.getCarerId() == null) {
            return;
        }
        if (isCarerDeleted(carer.getCarerId())) {
            removeEligibleCarerFromShift(bookingId, carer.getCarerId());
            return;
        }
        String key = ProjectionRedisKeys.eligibleCarersForShift(bookingId);
        try {
            String jsonValue = objectMapper.writeValueAsString(carer);
            redisTemplate.opsForHash().put(key, carer.getCarerId().toString(), jsonValue);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize eligible carer for shift: " + bookingId, e);
        }
    }

    /**
     * Atomically removes a single carer entry from {@code EligibleCarersPerShift:{bookingId}} via {@code HDEL}.
     */
    public void removeEligibleCarerFromShift(UUID bookingId, UUID carerId) {
        redisTemplate.opsForHash().delete(
                ProjectionRedisKeys.eligibleCarersForShift(bookingId),
                carerId.toString());
    }

    /**
     * Retrieves a single carer entry from {@code EligibleCarersPerShift:{bookingId}}, or {@code null} if absent.
     */
    public EligibleCarerDto getEligibleCarerForShift(UUID bookingId, UUID carerId) {
        Object raw = redisTemplate.opsForHash().get(
                ProjectionRedisKeys.eligibleCarersForShift(bookingId),
                carerId.toString());
        if (!(raw instanceof String jsonValue)) {
            return null;
        }
        try {
            return objectMapper.readValue(jsonValue, EligibleCarerDto.class);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize eligible carer for shift: " + bookingId, e);
        }
    }

    /**
     * Retrieves all available/assigned shifts for a carer from the {@code AvailableShiftsPerCarer:{carerId}} Hash.
     */
    public List<EligibleShiftDto> getAvailableShiftsForCarer(UUID carerId) {
        Map<Object, Object> entries = redisTemplate.opsForHash()
                .entries(ProjectionRedisKeys.availableShiftsForCarer(carerId));
        if (entries == null || entries.isEmpty()) {
            return new ArrayList<>();
        }
        List<EligibleShiftDto> shifts = new ArrayList<>(entries.size());
        for (Object value : entries.values()) {
            if (value instanceof String jsonValue) {
                try {
                    shifts.add(objectMapper.readValue(jsonValue, EligibleShiftDto.class));
                } catch (JacksonException e) {
                    throw new RuntimeException("Failed to deserialize available shifts for carer: " + carerId, e);
                }
            }
        }
        return shifts;
    }

    /**
     * Retrieves all booking IDs currently present in {@code AvailableShiftsPerCarer:{carerId}}.
     */
    public Set<UUID> getAvailableShiftIdsForCarer(UUID carerId) {
        Set<Object> fields = redisTemplate.opsForHash()
                .keys(ProjectionRedisKeys.availableShiftsForCarer(carerId));
        return toUuidSet(fields);
    }

    /**
     * Retrieves all eligible carers for a shift from the {@code EligibleCarersPerShift:{bookingId}} Hash.
     */
    public List<EligibleCarerDto> getEligibleCarersForShift(UUID bookingId) {
        Map<Object, Object> entries = redisTemplate.opsForHash()
                .entries(ProjectionRedisKeys.eligibleCarersForShift(bookingId));
        if (entries == null || entries.isEmpty()) {
            return new ArrayList<>();
        }
        List<EligibleCarerDto> carers = new ArrayList<>(entries.size());
        for (Object value : entries.values()) {
            if (value instanceof String jsonValue) {
                try {
                    carers.add(objectMapper.readValue(jsonValue, EligibleCarerDto.class));
                } catch (JacksonException e) {
                    throw new RuntimeException("Failed to deserialize eligible carers for shift: " + bookingId, e);
                }
            }
        }
        return carers;
    }

    /**
     * Retrieves all carer IDs currently present in {@code EligibleCarersPerShift:{bookingId}}.
     */
    public Set<UUID> getEligibleCarerIdsForShift(UUID bookingId) {
        Set<Object> fields = redisTemplate.opsForHash()
                .keys(ProjectionRedisKeys.eligibleCarersForShift(bookingId));
        return toUuidSet(fields);
    }

    /**
     * Clears the {@code EligibleCarersPerShift:{bookingId}} Hash without deleting {@code BookingData}.
     */
    public void clearEligibleCarersForShift(UUID bookingId) {
        redisTemplate.delete(ProjectionRedisKeys.eligibleCarersForShift(bookingId));
    }

    /**
     * Stores persistent carer source projection data (no TTL) and indexes the carer ID (RM-08 / #6, RM-22 / #35).
     */
    public void storeCarerData(UUID carerId, EligibilityRulesEngine.CarerProjection carerData) {
        String key = ProjectionRedisKeys.carerData(carerId);
        if (isCarerDeleted(carerId)) {
            redisTemplate.delete(key);
            redisTemplate.opsForSet().remove(ProjectionRedisKeys.CARER_INDEX_KEY, carerId.toString());
            return;
        }
        try {
            String jsonValue = objectMapper.writeValueAsString(carerData);
            redisTemplate.opsForValue().set(key, jsonValue);
            redisTemplate.opsForSet().add(ProjectionRedisKeys.CARER_INDEX_KEY, carerId.toString());
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize carer data: " + carerId, e);
        }
    }

    /**
     * Retrieves carer source projection data.
     */
    public EligibilityRulesEngine.CarerProjection getCarerData(UUID carerId) {
        String jsonValue = redisTemplate.opsForValue().get(ProjectionRedisKeys.carerData(carerId));
        if (jsonValue == null) {
            return null;
        }
        try {
            return objectMapper.readValue(jsonValue, EligibilityRulesEngine.CarerProjection.class);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize carer data: " + carerId, e);
        }
    }

    /**
     * Stores persistent booking source projection data (no TTL) and indexes the booking ID (RM-08 / #6, RM-22 / #35).
     */
    public void storeBookingData(UUID bookingId, EligibilityRulesEngine.BookingProjection bookingData) {
        String key = ProjectionRedisKeys.bookingData(bookingId);
        try {
            String jsonValue = objectMapper.writeValueAsString(bookingData);
            redisTemplate.opsForValue().set(key, jsonValue);
            redisTemplate.opsForSet().add(ProjectionRedisKeys.BOOKING_INDEX_KEY, bookingId.toString());
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize booking data: " + bookingId, e);
        }
    }

    /**
     * Retrieves booking source projection data.
     */
    public EligibilityRulesEngine.BookingProjection getBookingData(UUID bookingId) {
        String jsonValue = redisTemplate.opsForValue().get(ProjectionRedisKeys.bookingData(bookingId));
        if (jsonValue == null) {
            return null;
        }
        try {
            return objectMapper.readValue(jsonValue, EligibilityRulesEngine.BookingProjection.class);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize booking data: " + bookingId, e);
        }
    }

    /**
     * Marks a carer as erased and atomically removes all projections for that carer.
     * The tombstone is written BEFORE deleting keys so concurrent booking-event listeners
     * cannot resurrect the carer in Redis.
     */
    public void removeCarerProjections(UUID carerId) {
        markCarerDeleted(carerId);

        Set<UUID> bookingIdsToClean = new HashSet<>(getAvailableShiftIdsForCarer(carerId));
        for (String indexedBookingId : getAllBookingIds()) {
            bookingIdsToClean.add(UUID.fromString(indexedBookingId));
        }

        redisTemplate.opsForSet().remove(ProjectionRedisKeys.CARER_INDEX_KEY, carerId.toString());
        redisTemplate.delete(ProjectionRedisKeys.availableShiftsForCarer(carerId));
        redisTemplate.delete(ProjectionRedisKeys.carerData(carerId));

        for (UUID bookingId : bookingIdsToClean) {
            removeEligibleCarerFromShift(bookingId, carerId);
        }
    }

    /**
     * Removes a carer from shift eligibility Hashes except for shifts the carer is already booked on.
     * Uses atomic per-field {@code HDEL} and the {@code Index:Bookings} Set (no {@code KEYS *} scan).
     */
    public void removeCarerFromUnbookedShiftProjections(UUID carerId, Set<UUID> preservedBookingIds) {
        Set<UUID> bookingIdsToClean = new HashSet<>(getAvailableShiftIdsForCarer(carerId));
        for (String indexedBookingId : getAllBookingIds()) {
            bookingIdsToClean.add(UUID.fromString(indexedBookingId));
        }

        for (UUID bookingId : bookingIdsToClean) {
            if (preservedBookingIds != null && preservedBookingIds.contains(bookingId)) {
                continue;
            }
            removeEligibleCarerFromShift(bookingId, carerId);
        }
    }

    /**
     * Removes all projections for a specific booking (when booking is cancelled or completed).
     */
    public void removeBookingProjections(UUID bookingId) {
        EligibilityRulesEngine.BookingProjection existing = getBookingData(bookingId);
        Set<UUID> affectedCarers = new HashSet<>(getEligibleCarerIdsForShift(bookingId));
        if (existing != null && existing.getAssignedCarerId() != null) {
            affectedCarers.add(existing.getAssignedCarerId());
        }
        for (String indexedCarerId : getAllCarerIds()) {
            affectedCarers.add(UUID.fromString(indexedCarerId));
        }

        redisTemplate.opsForSet().remove(ProjectionRedisKeys.BOOKING_INDEX_KEY, bookingId.toString());
        redisTemplate.delete(ProjectionRedisKeys.eligibleCarersForShift(bookingId));
        redisTemplate.delete(ProjectionRedisKeys.bookingData(bookingId));

        for (UUID carerId : affectedCarers) {
            removeAvailableShiftForCarer(carerId, bookingId);
        }
    }

    /**
     * Returns all active carer IDs from the {@code Index:Carers} Set (replaces blocking {@code KEYS *}).
     */
    public Set<String> getAllCarerIds() {
        Set<String> members = redisTemplate.opsForSet().members(ProjectionRedisKeys.CARER_INDEX_KEY);
        return members == null ? Set.of() : members;
    }

    /**
     * Returns all active booking IDs from the {@code Index:Bookings} Set (replaces blocking {@code KEYS *}).
     */
    public Set<String> getAllBookingIds() {
        Set<String> members = redisTemplate.opsForSet().members(ProjectionRedisKeys.BOOKING_INDEX_KEY);
        return members == null ? Set.of() : members;
    }

    private static Set<UUID> toUuidSet(Set<Object> fields) {
        if (fields == null || fields.isEmpty()) {
            return Set.of();
        }
        Set<UUID> ids = new HashSet<>(fields.size());
        for (Object field : fields) {
            if (field instanceof String s) {
                ids.add(UUID.fromString(s));
            }
        }
        return ids;
    }
}
