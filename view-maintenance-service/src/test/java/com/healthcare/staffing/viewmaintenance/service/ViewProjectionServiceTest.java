package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ViewProjectionServiceTest {

    @Test
    void storesSourceDataAndHashProjectionsWithoutSilentTtlOrBlockingKeysScans() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> redisTemplate = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        @SuppressWarnings("unchecked")
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        @SuppressWarnings("unchecked")
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        ViewProjectionService service = new ViewProjectionService(redisTemplate, JsonMapper.builder().build());
        UUID orgId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        service.storeCarerData(carerId, new EligibilityRulesEngine.CarerProjection(
                carerId, orgId, "Synthetic", "Nurse", "RN", List.of("BLS"),
                "London", WorkAuthorization.UNRESTRICTED, 40));
        verify(valueOps).set(eq(ProjectionRedisKeys.carerData(carerId)), anyString());
        verify(valueOps, never()).set(eq(ProjectionRedisKeys.carerData(carerId)), anyString(), any(Duration.class));
        verify(setOps).add(ProjectionRedisKeys.CARER_INDEX_KEY, carerId.toString());

        service.storeBookingData(bookingId, new EligibilityRulesEngine.BookingProjection(
                bookingId, orgId, UUID.randomUUID(), "DAY", "RN", new BigDecimal("35.00"),
                List.of("BLS"), "London", null,
                Instant.parse("2027-06-01T08:00:00Z"), Instant.parse("2027-06-01T16:00:00Z")));
        verify(valueOps).set(eq(ProjectionRedisKeys.bookingData(bookingId)), anyString());
        verify(valueOps, never()).set(eq(ProjectionRedisKeys.bookingData(bookingId)), anyString(), any(Duration.class));
        verify(setOps).add(ProjectionRedisKeys.BOOKING_INDEX_KEY, bookingId.toString());

        EligibleShiftDto shift = new EligibleShiftDto(
                bookingId, orgId, UUID.randomUUID(), null, "DAY",
                Instant.parse("2027-06-01T08:00:00Z"), Instant.parse("2027-06-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0);
        service.putAvailableShiftForCarer(carerId, shift);
        verify(hashOps).put(eq(ProjectionRedisKeys.availableShiftsForCarer(carerId)), eq(bookingId.toString()), anyString());

        EligibleCarerDto carer = new EligibleCarerDto(
                carerId, orgId, "Synthetic", "Nurse", "London", "RN", List.of("BLS"), 40, 0.0, true);
        service.putEligibleCarerForShift(bookingId, carer);
        verify(hashOps).put(eq(ProjectionRedisKeys.eligibleCarersForShift(bookingId)), eq(carerId.toString()), anyString());

        // Never calls blocking Redis KEYS *
        service.getAllCarerIds();
        service.getAllBookingIds();
        verify(redisTemplate, never()).keys(anyString());
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void concurrentHashProjectionUpdatesPreserveAllChangesWithoutLostUpdates() throws Exception {
        InMemoryRedis backing = new InMemoryRedis();
        ViewProjectionService service = new ViewProjectionService(backing.template(), JsonMapper.builder().build());

        UUID orgId = UUID.randomUUID();
        UUID sharedCarerId = UUID.randomUUID();
        UUID sharedBookingId = UUID.randomUUID();
        int threads = 16;

        ExecutorService pool = Executors.newFixedThreadPool(threads * 2);
        CountDownLatch ready = new CountDownLatch(threads * 2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new java.util.ArrayList<>();

        try {
            // 16 concurrent threads adding distinct shifts to the SAME carer hash
            for (int i = 0; i < threads; i++) {
                UUID bookingId = UUID.randomUUID();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    service.putAvailableShiftForCarer(sharedCarerId, new EligibleShiftDto(
                            bookingId, orgId, UUID.randomUUID(), null, "DAY",
                            Instant.parse("2027-06-01T08:00:00Z"), Instant.parse("2027-06-01T16:00:00Z"),
                            "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0));
                }));
            }

            // 16 concurrent threads adding distinct carers to the SAME shift hash
            for (int i = 0; i < threads; i++) {
                UUID carerId = UUID.randomUUID();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    service.putEligibleCarerForShift(sharedBookingId, new EligibleCarerDto(
                            carerId, orgId, "Carer", "Concurrent", "London", "RN", List.of("BLS"), 40, 0.0, true));
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(threads, service.getAvailableShiftsForCarer(sharedCarerId).size(),
                "All concurrent HSET additions to AvailableShiftsPerCarer must survive");
        assertEquals(threads, service.getEligibleCarersForShift(sharedBookingId).size(),
                "All concurrent HSET additions to EligibleCarersPerShift must survive");
    }

    @Test
    void deletedCarerTombstonePreventsLateConcurrentBookingWritesFromResurrectingErasedCarer() {
        InMemoryRedis backing = new InMemoryRedis();
        ViewProjectionService service = new ViewProjectionService(backing.template(), JsonMapper.builder().build());

        UUID orgId = UUID.randomUUID();
        UUID erasedCarerId = UUID.randomUUID();
        UUID activeCarerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();

        service.removeCarerProjections(erasedCarerId);
        assertTrue(service.isCarerDeleted(erasedCarerId));

        // Simulate late concurrent writes carrying a pre-purge snapshot of erasedCarerId
        service.storeCarerData(erasedCarerId, new EligibilityRulesEngine.CarerProjection(
                erasedCarerId, orgId, "Erased", "Nurse", "RN", List.of("BLS"),
                "London", WorkAuthorization.UNRESTRICTED, 40));
        service.putAvailableShiftForCarer(erasedCarerId, new EligibleShiftDto(
                bookingId, orgId, UUID.randomUUID(), null, "DAY",
                Instant.parse("2027-06-01T08:00:00Z"), Instant.parse("2027-06-01T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 0.0));
        service.putEligibleCarerForShift(bookingId, new EligibleCarerDto(
                erasedCarerId, orgId, "Erased", "Nurse", "London", "RN", List.of("BLS"), 40, 1.0, true));
        service.putEligibleCarerForShift(bookingId, new EligibleCarerDto(
                activeCarerId, orgId, "Active", "Nurse", "London", "RN", List.of("BLS"), 40, 2.0, true));

        assertNull(service.getCarerData(erasedCarerId), "Deleted carer data must not be resurrected");
        assertTrue(service.getAvailableShiftsForCarer(erasedCarerId).isEmpty(),
                "Deleted carer shift hash must not be resurrected");
        List<EligibleCarerDto> shiftCarers = service.getEligibleCarersForShift(bookingId);
        assertEquals(1, shiftCarers.size());
        assertEquals(activeCarerId, shiftCarers.getFirst().getCarerId());
    }

    static final class InMemoryRedis {
        private final Map<String, String> values = new ConcurrentHashMap<>();
        private final Map<String, Map<Object, Object>> hashes = new ConcurrentHashMap<>();
        private final Map<String, Set<String>> sets = new ConcurrentHashMap<>();

        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> template() {
            RedisTemplate<String, String> template = mock(RedisTemplate.class);
            ValueOperations<String, String> valueOps = mock(ValueOperations.class);
            HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
            SetOperations<String, String> setOps = mock(SetOperations.class);

            lenient().when(template.opsForValue()).thenReturn(valueOps);
            lenient().when(template.opsForHash()).thenReturn(hashOps);
            lenient().when(template.opsForSet()).thenReturn(setOps);

            lenient().doAnswer(inv -> {
                values.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString());
            lenient().doAnswer(inv -> {
                values.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
            lenient().when(valueOps.get(anyString())).thenAnswer(inv -> values.get(inv.getArgument(0)));

            lenient().doAnswer(inv -> {
                hashes.computeIfAbsent(inv.getArgument(0), k -> new ConcurrentHashMap<>())
                        .put(inv.getArgument(1), inv.getArgument(2));
                return null;
            }).when(hashOps).put(anyString(), any(), any());
            lenient().when(hashOps.get(anyString(), any())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? null : map.get(inv.getArgument(1));
            });
            lenient().when(hashOps.entries(anyString())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? Map.of() : Map.copyOf(map);
            });
            lenient().when(hashOps.keys(anyString())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? Set.of() : Set.copyOf(map.keySet());
            });
            lenient().when(hashOps.delete(anyString(), any(Object[].class))).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                if (map == null) {
                    return 0L;
                }
                long removed = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof Object[] arr) {
                        for (Object item : arr) {
                            if (map.remove(item) != null) removed++;
                        }
                    } else if (map.remove(arg) != null) {
                        removed++;
                    }
                }
                return removed;
            });

            lenient().when(setOps.add(anyString(), any(String[].class))).thenAnswer(inv -> {
                Set<String> set = sets.computeIfAbsent(inv.getArgument(0), k -> ConcurrentHashMap.newKeySet());
                long added = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof String[] arr) {
                        for (String item : arr) {
                            if (set.add(item)) added++;
                        }
                    } else if (arg instanceof String s && set.add(s)) {
                        added++;
                    }
                }
                return added;
            });
            lenient().when(setOps.remove(anyString(), any(Object[].class))).thenAnswer(inv -> {
                Set<String> set = sets.get(inv.getArgument(0));
                if (set == null) {
                    return 0L;
                }
                long removed = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof Object[] arr) {
                        for (Object item : arr) {
                            if (set.remove(item)) removed++;
                        }
                    } else if (set.remove(arg)) {
                        removed++;
                    }
                }
                return removed;
            });
            lenient().when(setOps.members(anyString())).thenAnswer(inv -> {
                Set<String> set = sets.get(inv.getArgument(0));
                return set == null ? Set.of() : Set.copyOf(set);
            });

            lenient().when(template.delete(anyString())).thenAnswer(inv -> {
                String key = inv.getArgument(0);
                boolean removed = values.remove(key) != null;
                removed |= hashes.remove(key) != null;
                removed |= sets.remove(key) != null;
                return removed;
            });
            return template;
        }
    }
}
