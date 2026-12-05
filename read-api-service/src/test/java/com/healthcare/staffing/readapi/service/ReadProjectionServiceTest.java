package com.healthcare.staffing.readapi.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReadProjectionServiceTest {

    @Test
    void deserializesAndFiltersProjectionsWithJackson3() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> template = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);

        JsonMapper mapper = JsonMapper.builder().build();
        ReadProjectionService service = new ReadProjectionService(template, mapper);

        UUID carerId = UUID.randomUUID();
        UUID bookingNear = UUID.randomUUID();
        UUID bookingFar = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();

        List<EligibleShiftDto> storedShifts = List.of(
                new EligibleShiftDto(bookingFar, facilityId, null, "NIGHT",
                        LocalDateTime.of(2027, 6, 1, 20, 0), LocalDateTime.of(2027, 6, 2, 8, 0),
                        "RN", new BigDecimal("41.25"), "Manchester", null, List.of("BLS"), "OPEN", 30.0),
                new EligibleShiftDto(bookingNear, facilityId, null, "DAY",
                        LocalDateTime.of(2027, 6, 1, 8, 0), LocalDateTime.of(2027, 6, 1, 16, 0),
                        "RN", new BigDecimal("35.50"), "London", null, List.of("BLS"), "OPEN", 5.0)
        );
        when(valueOps.get("AvailableShiftsPerCarer:" + carerId)).thenReturn(mapper.writeValueAsString(storedShifts));

        List<EligibleShiftDto> sorted = service.getEligibleShiftsForCarerSortedByDistance(carerId);
        assertEquals(2, sorted.size());
        assertEquals(bookingNear, sorted.get(0).getBookingId());
        assertEquals(new BigDecimal("35.50"), sorted.get(0).getHourlyRate());
        assertEquals(1, service.getEligibleShiftsForCarerWithinDistance(carerId, 10.0).size());

        List<EligibleCarerDto> storedCarers = List.of(
                new EligibleCarerDto(carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                        "London", "RN", List.of("BLS"), "CITIZEN", 50, 5.0, true)
        );
        when(valueOps.get("EligibleCarersPerShift:" + bookingNear)).thenReturn(mapper.writeValueAsString(storedCarers));
        assertEquals(1, service.getEligibleCarersForShiftByGrade(bookingNear, "RN").size());
        assertTrue(service.getEligibleShiftsForCarer(UUID.randomUUID()).isEmpty());

        UUID corruptCarerId = UUID.randomUUID();
        when(valueOps.get("AvailableShiftsPerCarer:" + corruptCarerId)).thenReturn("{not-valid-json");
        RuntimeException err = assertThrows(RuntimeException.class,
                () -> service.getEligibleShiftsForCarer(corruptCarerId));
        assertTrue(err.getMessage().contains("Failed to deserialize"));
    }
}
