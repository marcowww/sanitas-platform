package com.healthcare.staffing.viewmaintenance.service;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class ViewProjectionService {
    
    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    
    // Redis key prefixes
    private static final String AVAILABLE_SHIFTS_PREFIX = "AvailableShiftsPerCarer:";
    private static final String ELIGIBLE_CARERS_PREFIX = "EligibleCarersPerShift:";
    private static final String CARER_DATA_PREFIX = "CarerData:";
    private static final String BOOKING_DATA_PREFIX = "BookingData:";
    private static final String DELETED_CARER_PREFIX = "DeletedCarer:";

    // TTL for projections (24 hours) and deleted-carer tombstone (48 hours > projection TTL so
    // concurrent booking listeners reading pre-purge CarerData cannot resurrect an erased carer)
    private static final Duration PROJECTION_TTL = Duration.ofHours(24);
    private static final Duration DELETED_TOMBSTONE_TTL = Duration.ofHours(48);

    @Autowired
    public ViewProjectionService(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Marks a carer as erased so concurrent projection writers cannot re-introduce their data.
     */
    public void markCarerDeleted(UUID carerId) {
        redisTemplate.opsForValue().set(DELETED_CARER_PREFIX + carerId.toString(), "1", DELETED_TOMBSTONE_TTL);
    }

    /**
     * Returns true if a deleted-carer tombstone is present for {@code carerId}.
     */
    public boolean isCarerDeleted(UUID carerId) {
        return carerId != null && redisTemplate.opsForValue().get(DELETED_CARER_PREFIX + carerId.toString()) != null;
    }

    /**
     * Updates the list of available shifts for a specific carer (suppressed if carer has been erased).
     */
    public void updateAvailableShiftsForCarer(UUID carerId, List<EligibleShiftDto> eligibleShifts) {
        String key = AVAILABLE_SHIFTS_PREFIX + carerId.toString();
        if (isCarerDeleted(carerId)) {
            redisTemplate.delete(key);
            return;
        }
        try {
            String jsonValue = objectMapper.writeValueAsString(eligibleShifts);
            redisTemplate.opsForValue().set(key, jsonValue, PROJECTION_TTL);
            // Keep CarerData ownership metadata alive at least as long as the shift list
            redisTemplate.expire(CARER_DATA_PREFIX + carerId.toString(), PROJECTION_TTL);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize eligible shifts for carer: " + carerId, e);
        }
    }

    /**
     * Updates the list of eligible carers for a specific shift, filtering out any erased carers.
     */
    public void updateEligibleCarersForShift(UUID bookingId, List<EligibleCarerDto> eligibleCarers) {
        String key = ELIGIBLE_CARERS_PREFIX + bookingId.toString();
        List<EligibleCarerDto> activeCarers = eligibleCarers == null
                ? List.of()
                : eligibleCarers.stream()
                        .filter(carer -> carer != null && !isCarerDeleted(carer.getCarerId()))
                        .toList();
        try {
            String jsonValue = objectMapper.writeValueAsString(activeCarers);
            redisTemplate.opsForValue().set(key, jsonValue, PROJECTION_TTL);
            // Keep BookingData ownership metadata alive at least as long as the eligible-carer list
            redisTemplate.expire(BOOKING_DATA_PREFIX + bookingId.toString(), PROJECTION_TTL);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize eligible carers for shift: " + bookingId, e);
        }
    }

    /**
     * Retrieves available shifts for a carer
     */
    public List<EligibleShiftDto> getAvailableShiftsForCarer(UUID carerId) {
        String key = AVAILABLE_SHIFTS_PREFIX + carerId.toString();
        String jsonValue = redisTemplate.opsForValue().get(key);
        
        if (jsonValue == null) {
            return new ArrayList<>(); // Return empty mutable list if not found
        }
        
        try {
            return objectMapper.readValue(jsonValue, new TypeReference<List<EligibleShiftDto>>() {});
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize available shifts for carer: " + carerId, e);
        }
    }

    /**
     * Retrieves eligible carers for a shift
     */
    public List<EligibleCarerDto> getEligibleCarersForShift(UUID bookingId) {
        String key = ELIGIBLE_CARERS_PREFIX + bookingId.toString();
        String jsonValue = redisTemplate.opsForValue().get(key);
        
        if (jsonValue == null) {
            return new ArrayList<>(); // Return empty mutable list if not found
        }
        
        try {
            return objectMapper.readValue(jsonValue, new TypeReference<List<EligibleCarerDto>>() {});
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize eligible carers for shift: " + bookingId, e);
        }
    }

    /**
     * Stores carer data for eligibility calculations (suppressed if carer has been erased).
     */
    public void storeCarerData(UUID carerId, EligibilityRulesEngine.CarerProjection carerData) {
        String key = CARER_DATA_PREFIX + carerId.toString();
        if (isCarerDeleted(carerId)) {
            redisTemplate.delete(key);
            return;
        }
        try {
            String jsonValue = objectMapper.writeValueAsString(carerData);
            redisTemplate.opsForValue().set(key, jsonValue, PROJECTION_TTL);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize carer data: " + carerId, e);
        }
    }

    /**
     * Retrieves carer data for eligibility calculations
     */
    public EligibilityRulesEngine.CarerProjection getCarerData(UUID carerId) {
        String key = CARER_DATA_PREFIX + carerId.toString();
        String jsonValue = redisTemplate.opsForValue().get(key);
        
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
     * Stores booking data for eligibility calculations
     */
    public void storeBookingData(UUID bookingId, EligibilityRulesEngine.BookingProjection bookingData) {
        String key = BOOKING_DATA_PREFIX + bookingId.toString();
        try {
            String jsonValue = objectMapper.writeValueAsString(bookingData);
            redisTemplate.opsForValue().set(key, jsonValue, PROJECTION_TTL);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to serialize booking data: " + bookingId, e);
        }
    }

    /**
     * Retrieves booking data for eligibility calculations
     */
    public EligibilityRulesEngine.BookingProjection getBookingData(UUID bookingId) {
        String key = BOOKING_DATA_PREFIX + bookingId.toString();
        String jsonValue = redisTemplate.opsForValue().get(key);
        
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
     * Marks a carer as erased and removes all projections for that carer.
     * The tombstone is written BEFORE deleting keys so concurrent booking-event listeners
     * that read CarerData right before deletion cannot resurrect the carer in Redis.
     */
    public void removeCarerProjections(UUID carerId) {
        markCarerDeleted(carerId);

        String availableShiftsKey = AVAILABLE_SHIFTS_PREFIX + carerId.toString();
        String carerDataKey = CARER_DATA_PREFIX + carerId.toString();

        redisTemplate.delete(availableShiftsKey);
        redisTemplate.delete(carerDataKey);

        // Also remove this carer from all shift eligibility lists
        removeCarerFromAllShiftProjections(carerId);
    }

    /**
     * Removes a carer from shift eligibility lists except for shifts the carer is already booked on.
     * Preserves CarerData and booked shift assignments across profile/status recalculations.
     */
    public void removeCarerFromUnbookedShiftProjections(UUID carerId, Set<UUID> preservedBookingIds) {
        Set<String> shiftKeys = redisTemplate.keys(ELIGIBLE_CARERS_PREFIX + "*");
        if (shiftKeys == null) {
            return;
        }

        for (String key : shiftKeys) {
            UUID bookingId = UUID.fromString(key.substring(ELIGIBLE_CARERS_PREFIX.length()));
            if (preservedBookingIds != null && preservedBookingIds.contains(bookingId)) {
                continue;
            }
            List<EligibleCarerDto> eligibleCarers = new ArrayList<>(getEligibleCarersForShift(bookingId));
            boolean removed = eligibleCarers.removeIf(carer -> carer.getCarerId().equals(carerId));
            if (removed) {
                updateEligibleCarersForShift(bookingId, eligibleCarers);
            }
        }
    }

    /**
     * Removes all projections for a specific booking (when booking is cancelled)
     */
    public void removeBookingProjections(UUID bookingId) {
        String eligibleCarersKey = ELIGIBLE_CARERS_PREFIX + bookingId.toString();
        String bookingDataKey = BOOKING_DATA_PREFIX + bookingId.toString();
        
        redisTemplate.delete(eligibleCarersKey);
        redisTemplate.delete(bookingDataKey);
        
        // Also need to remove this booking from all carer availability lists
        removeBookingFromAllCarerProjections(bookingId);
    }

    /**
     * Gets all carer IDs that have projections
     */
    public Set<String> getAllCarerIds() {
        return redisTemplate.keys(CARER_DATA_PREFIX + "*")
            .stream()
            .map(key -> key.substring(CARER_DATA_PREFIX.length()))
            .collect(java.util.stream.Collectors.toSet());
    }

    /**
     * Gets all booking IDs that have projections
     */
    public Set<String> getAllBookingIds() {
        return redisTemplate.keys(BOOKING_DATA_PREFIX + "*")
            .stream()
            .map(key -> key.substring(BOOKING_DATA_PREFIX.length()))
            .collect(java.util.stream.Collectors.toSet());
    }

    /**
     * Private helper method to remove a carer from all shift eligibility lists
     */
    private void removeCarerFromAllShiftProjections(UUID carerId) {
        Set<String> shiftKeys = redisTemplate.keys(ELIGIBLE_CARERS_PREFIX + "*");
        if (shiftKeys == null) {
            return;
        }

        for (String key : shiftKeys) {
            UUID bookingId = UUID.fromString(key.substring(ELIGIBLE_CARERS_PREFIX.length()));
            List<EligibleCarerDto> eligibleCarers = new ArrayList<>(getEligibleCarersForShift(bookingId));
            if (eligibleCarers.removeIf(carer -> carer.getCarerId().equals(carerId))) {
                updateEligibleCarersForShift(bookingId, eligibleCarers);
            }
        }
    }

    /**
     * Private helper method to remove a booking from all carer availability lists
     */
    private void removeBookingFromAllCarerProjections(UUID bookingId) {
        Set<String> carerKeys = redisTemplate.keys(AVAILABLE_SHIFTS_PREFIX + "*");
        if (carerKeys == null) {
            return;
        }

        for (String key : carerKeys) {
            UUID carerId = UUID.fromString(key.substring(AVAILABLE_SHIFTS_PREFIX.length()));
            List<EligibleShiftDto> availableShifts = new ArrayList<>(getAvailableShiftsForCarer(carerId));
            if (availableShifts.removeIf(shift -> shift.getBookingId().equals(bookingId))) {
                updateAvailableShiftsForCarer(carerId, availableShifts);
            }
        }
    }
}
