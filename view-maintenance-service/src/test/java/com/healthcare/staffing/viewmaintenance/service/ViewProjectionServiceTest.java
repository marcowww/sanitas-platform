package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ViewProjectionServiceTest {

    @Test
    void renewsOwnershipMetadataTtlWhenUpdatingProjectionLists() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> redisTemplate = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        ViewProjectionService service = new ViewProjectionService(redisTemplate, JsonMapper.builder().build());
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Duration expectedTtl = Duration.ofHours(24);

        service.updateAvailableShiftsForCarer(carerId, List.<EligibleShiftDto>of());
        verify(valueOps).set(eq("AvailableShiftsPerCarer:" + carerId), anyString(), eq(expectedTtl));
        verify(redisTemplate).expire("CarerData:" + carerId, expectedTtl);

        service.updateEligibleCarersForShift(bookingId, List.<EligibleCarerDto>of());
        verify(valueOps).set(eq("EligibleCarersPerShift:" + bookingId), anyString(), eq(expectedTtl));
        verify(redisTemplate).expire("BookingData:" + bookingId, expectedTtl);
    }

    @Test
    void deletedCarerTombstonePreventsLateConcurrentBookingWritesFromResurrectingErasedCarer() {
        Map<String, String> store = new ConcurrentHashMap<>();
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> redisTemplate = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(redisTemplate.delete(anyString())).thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);
        when(redisTemplate.keys(anyString())).thenAnswer(inv -> {
            String pattern = inv.getArgument(0);
            String prefix = pattern.endsWith("*") ? pattern.substring(0, pattern.length() - 1) : pattern;
            return store.keySet().stream().filter(k -> k.startsWith(prefix)).collect(Collectors.toSet());
        });

        ViewProjectionService service = new ViewProjectionService(redisTemplate, JsonMapper.builder().build());
        UUID orgId = UUID.randomUUID();
        UUID erasedCarerId = UUID.randomUUID();
        UUID activeCarerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        // Purge erasedCarerId (writes DeletedCarer tombstone before deleting keys)
        service.removeCarerProjections(erasedCarerId);
        assertTrue(service.isCarerDeleted(erasedCarerId));

        // Simulate late concurrent writes carrying a pre-purge snapshot of erasedCarerId
        service.storeCarerData(erasedCarerId, new EligibilityRulesEngine.CarerProjection(
                erasedCarerId, orgId, "Erased", "Nurse", "RN", List.of("BLS"),
                "London", WorkAuthorization.UNRESTRICTED, 40));
        service.updateAvailableShiftsForCarer(erasedCarerId, List.of(new EligibleShiftDto()));
        service.updateEligibleCarersForShift(bookingId, List.of(
                new EligibleCarerDto(erasedCarerId, orgId, "Erased", "Nurse", "London", "RN", List.of("BLS"), 40, 1.0, true),
                new EligibleCarerDto(activeCarerId, orgId, "Active", "Nurse", "London", "RN", List.of("BLS"), 40, 2.0, true)
        ));

        assertNull(service.getCarerData(erasedCarerId), "Deleted carer data must not be resurrected");
        assertFalse(store.containsKey("AvailableShiftsPerCarer:" + erasedCarerId),
                "Deleted carer shift list must not be resurrected");
        List<EligibleCarerDto> shiftCarers = service.getEligibleCarersForShift(bookingId);
        assertEquals(1, shiftCarers.size());
        assertEquals(activeCarerId, shiftCarers.getFirst().getCarerId());
    }
}
