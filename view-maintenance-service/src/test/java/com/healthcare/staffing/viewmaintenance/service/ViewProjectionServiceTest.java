package com.healthcare.staffing.viewmaintenance.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
}
