package com.healthcare.staffing.readapi.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReadProjectionServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID FAC_2 = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    private static SanitasPrincipal orgAdmin(UUID orgId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("admin-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal facilityManager(UUID orgId, UUID... facilityIds) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("fm-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS,
                        java.util.Arrays.stream(facilityIds).map(UUID::toString).toList())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal carer(UUID orgId, UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("carer-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    @Test
    void deserializesHashEntriesFiltersAndEnforcesTenancyAndSelfScopingWithJackson3() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> template = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        @SuppressWarnings("unchecked")
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);
        when(template.opsForHash()).thenReturn(hashOps);

        JsonMapper mapper = JsonMapper.builder().build();
        ReadProjectionService service = new ReadProjectionService(template, mapper);

        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        UUID bookingNear = UUID.randomUUID();
        UUID bookingFar = UUID.randomUUID();

        EligibleShiftDto farShift = new EligibleShiftDto(bookingFar, ORG_A, FAC_2, null, "NIGHT",
                LocalDateTime.of(2027, 6, 1, 20, 0), LocalDateTime.of(2027, 6, 2, 8, 0),
                "RN", new BigDecimal("41.25"), "Manchester", null, List.of("BLS"), "OPEN", 30.0);
        EligibleShiftDto nearShift = new EligibleShiftDto(bookingNear, ORG_A, FAC_1, null, "DAY",
                LocalDateTime.of(2027, 6, 1, 8, 0), LocalDateTime.of(2027, 6, 1, 16, 0),
                "RN", new BigDecimal("35.50"), "London", null, List.of("BLS"), "OPEN", 5.0);

        Map<Object, Object> shiftHash = Map.of(
                bookingFar.toString(), mapper.writeValueAsString(farShift),
                bookingNear.toString(), mapper.writeValueAsString(nearShift)
        );
        when(valueOps.get(ProjectionRedisKeys.carerData(carerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(carerId))).thenReturn(shiftHash);
        when(valueOps.get(ProjectionRedisKeys.bookingData(bookingNear)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A, "facilityId", FAC_1)));

        SanitasPrincipal selfCarer = carer(ORG_A, carerId);
        SanitasPrincipal fmFac1 = facilityManager(ORG_A, FAC_1);
        SanitasPrincipal fmFac2 = facilityManager(ORG_A, FAC_2);
        SanitasPrincipal orgBAdmin = orgAdmin(ORG_B);

        // Self-carer sees all eligible shifts in their org, sorted/filtered
        List<EligibleShiftDto> sorted = service.getEligibleShiftsForCarerSortedByDistance(selfCarer, carerId);
        assertEquals(2, sorted.size());
        assertEquals(bookingNear, sorted.get(0).getBookingId());
        assertEquals(new BigDecimal("35.50"), sorted.get(0).getHourlyRate());
        assertEquals(1, service.getEligibleShiftsForCarerWithinDistance(selfCarer, carerId, 10.0).size());

        // Carer CANNOT read another carer's feed
        assertThrows(DomainForbiddenException.class,
                () -> service.getEligibleShiftsForCarer(carer(ORG_A, otherCarerId), carerId));

        // Facility manager for FAC_1 sees only FAC_1 shifts from carer's feed
        List<EligibleShiftDto> fmFiltered = service.getEligibleShiftsForCarer(fmFac1, carerId);
        assertEquals(1, fmFiltered.size());
        assertEquals(bookingNear, fmFiltered.getFirst().getBookingId());

        // Cross-org admin CANNOT read ORG_A carer feed
        assertThrows(DomainForbiddenException.class,
                () -> service.getEligibleShiftsForCarer(orgBAdmin, carerId));

        // Shift eligible-carers lookup enforces org + facility ownership (PII-minimised EligibleCarerDto)
        EligibleCarerDto eligibleCarer = new EligibleCarerDto(carerId, ORG_A, "Synthetic", "Nurse",
                "London", "RN", List.of("BLS"), 50, 5.0, true);
        Map<Object, Object> carerHash = Map.of(carerId.toString(), mapper.writeValueAsString(eligibleCarer));
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(bookingNear))).thenReturn(carerHash);
        assertEquals(1, service.getEligibleCarersForShiftByGrade(fmFac1, bookingNear, "RN").size());
        assertThrows(DomainForbiddenException.class,
                () -> service.getEligibleCarersForShift(fmFac2, bookingNear));
        assertThrows(DomainForbiddenException.class,
                () -> service.getEligibleCarersForShift(orgBAdmin, bookingNear));

        // Orphaned shift projection without BookingData ownership metadata fails closed with 503
        UUID orphanShift = UUID.randomUUID();
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(orphanShift))).thenReturn(carerHash);
        DownstreamServiceException orphanShiftError = assertThrows(DownstreamServiceException.class,
                () -> service.getEligibleCarersForShift(orgAdmin(ORG_A), orphanShift));
        assertEquals(503, orphanShiftError.getStatusCode());

        // Orphaned carer projection without CarerData ownership metadata fails closed with 503
        UUID orphanCarer = UUID.randomUUID();
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(orphanCarer))).thenReturn(shiftHash);
        DownstreamServiceException orphanCarerError = assertThrows(DownstreamServiceException.class,
                () -> service.getEligibleShiftsForCarer(orgAdmin(ORG_A), orphanCarer));
        assertEquals(503, orphanCarerError.getStatusCode());

        // Missing projection returns empty list cleanly
        assertTrue(service.getEligibleShiftsForCarer(orgAdmin(ORG_A), UUID.randomUUID()).isEmpty());

        // Corrupt JSON fails loudly
        UUID corruptCarerId = UUID.randomUUID();
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(corruptCarerId)))
                .thenReturn(Map.of(UUID.randomUUID().toString(), "{not-valid-json"));
        RuntimeException err = assertThrows(RuntimeException.class,
                () -> service.getEligibleShiftsForCarer(orgAdmin(ORG_A), corruptCarerId));
        assertTrue(err.getMessage().contains("Failed to deserialize"));
    }
}
