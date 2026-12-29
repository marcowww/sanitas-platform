package com.healthcare.staffing.readapi.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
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
    void deserializesHashEntriesPaginatesFiltersAndDistinguishesMissingVsEmptyProjections() {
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
        UUID emptyCarerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        UUID bookingNear = UUID.randomUUID();
        UUID bookingFar = UUID.randomUUID();
        UUID emptyBooking = UUID.randomUUID();

        EligibleShiftDto farShift = new EligibleShiftDto(bookingFar, ORG_A, FAC_2, null, "NIGHT",
                Instant.parse("2027-06-01T20:00:00Z"), Instant.parse("2027-06-02T08:00:00Z"),
                "RN", new BigDecimal("41.25"), "Watford", null, List.of("BLS"), "OPEN", 15.3);
        EligibleShiftDto nearShift = new EligibleShiftDto(bookingNear, ORG_A, FAC_1, null, "DAY",
                Instant.parse("2027-06-01T08:00:00Z"), Instant.parse("2027-06-01T16:00:00Z"),
                "RN", new BigDecimal("35.50"), "London", null, List.of("BLS"), "OPEN", 5.0);

        Map<Object, Object> shiftHash = Map.of(
                bookingFar.toString(), mapper.writeValueAsString(farShift),
                bookingNear.toString(), mapper.writeValueAsString(nearShift)
        );
        when(valueOps.get(ProjectionRedisKeys.carerData(carerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(valueOps.get(ProjectionRedisKeys.carerData(emptyCarerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(carerId))).thenReturn(shiftHash);
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(emptyCarerId))).thenReturn(Map.of());
        when(valueOps.get(ProjectionRedisKeys.bookingData(bookingNear)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A, "facilityId", FAC_1)));
        when(valueOps.get(ProjectionRedisKeys.bookingData(emptyBooking)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A, "facilityId", FAC_1)));
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(emptyBooking))).thenReturn(Map.of());

        SanitasPrincipal selfCarer = carer(ORG_A, carerId);
        SanitasPrincipal fmFac1 = facilityManager(ORG_A, FAC_1);
        SanitasPrincipal fmFac2 = facilityManager(ORG_A, FAC_2);
        SanitasPrincipal orgAAdmin = orgAdmin(ORG_A);
        SanitasPrincipal orgBAdmin = orgAdmin(ORG_B);

        // Self-carer sees paginated eligible shifts in their org, sorted & filtered by miles
        PageResponse<EligibleShiftDto> page0 = service.getEligibleShiftsForCarerPage(
                selfCarer, carerId, null, true, 0, 1);
        assertEquals(2, page0.totalElements());
        assertEquals(2, page0.totalPages());
        assertTrue(page0.first());
        assertFalse(page0.last());
        assertEquals(bookingNear, page0.content().getFirst().getBookingId());
        assertEquals(5.0, page0.content().getFirst().getDistanceMiles());

        PageResponse<EligibleShiftDto> filteredPage = service.getEligibleShiftsForCarerPage(
                selfCarer, carerId, 10.0, true, 0, 20);
        assertEquals(1, filteredPage.totalElements());
        assertEquals(bookingNear, filteredPage.content().getFirst().getBookingId());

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

        // Known entity with zero matches returns 200 empty list/page cleanly
        PageResponse<EligibleShiftDto> emptyCarerPage = service.getEligibleShiftsForCarerPage(
                orgAAdmin, emptyCarerId, null, false, 0, 20);
        assertEquals(0, emptyCarerPage.totalElements());
        assertTrue(emptyCarerPage.content().isEmpty());
        assertTrue(service.getEligibleCarersForShift(fmFac1, emptyBooking).isEmpty());

        // Missing projection throws ResourceNotFoundException (HTTP 404) instead of returning empty []
        UUID unknownCarerId = UUID.randomUUID();
        UUID unknownShiftId = UUID.randomUUID();
        assertThrows(ResourceNotFoundException.class,
                () -> service.getEligibleShiftsForCarer(orgAAdmin, unknownCarerId));
        assertThrows(ResourceNotFoundException.class,
                () -> service.getEligibleCarersForShift(orgAAdmin, unknownShiftId));
        assertThrows(ResourceNotFoundException.class,
                () -> service.isCarerEligibleForShift(orgAAdmin, carerId, unknownShiftId));
        assertThrows(ResourceNotFoundException.class,
                () -> service.isCarerEligibleForShift(orgAAdmin, unknownCarerId, bookingNear));

        // Orphaned shift/carer projections without ownership metadata still fail closed with 503
        UUID orphanShift = UUID.randomUUID();
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(orphanShift))).thenReturn(carerHash);
        DownstreamServiceException orphanShiftError = assertThrows(DownstreamServiceException.class,
                () -> service.getEligibleCarersForShift(orgAAdmin, orphanShift));
        assertEquals(503, orphanShiftError.getStatusCode());

        UUID orphanCarer = UUID.randomUUID();
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(orphanCarer))).thenReturn(shiftHash);
        DownstreamServiceException orphanCarerError = assertThrows(DownstreamServiceException.class,
                () -> service.getEligibleShiftsForCarer(orgAAdmin, orphanCarer));
        assertEquals(503, orphanCarerError.getStatusCode());

        // Corrupt JSON fails loudly
        UUID corruptCarerId = UUID.randomUUID();
        when(valueOps.get(ProjectionRedisKeys.carerData(corruptCarerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(corruptCarerId)))
                .thenReturn(Map.of(UUID.randomUUID().toString(), "{not-valid-json"));
        RuntimeException err = assertThrows(RuntimeException.class,
                () -> service.getEligibleShiftsForCarer(orgAAdmin, corruptCarerId));
        assertTrue(err.getMessage().contains("Failed to deserialize"));
    }

    @Test
    void redisHealthProbeReflectsRealPingStatusAndHandlesErrorsSafely() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> template = mock(RedisTemplate.class);
        ReadProjectionService service = new ReadProjectionService(template, JsonMapper.builder().build());

        when(template.execute(any(RedisCallback.class))).thenReturn("PONG");
        assertTrue(service.isRedisHealthy());

        when(template.execute(any(RedisCallback.class))).thenReturn(null);
        assertFalse(service.isRedisHealthy());

        when(template.execute(any(RedisCallback.class))).thenThrow(new RuntimeException("Connection refused: redis:6379"));
        assertFalse(service.isRedisHealthy());
    }

    @Test
    void filtersOutPastOpenShiftsFromBothFeedsWhileRetainingFutureOpenAndBookedShifts() {
        @SuppressWarnings("unchecked")
        RedisTemplate<String, String> template = mock(RedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        @SuppressWarnings("unchecked")
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);
        when(template.opsForHash()).thenReturn(hashOps);

        JsonMapper mapper = JsonMapper.builder().build();
        java.time.Clock fixedClock = java.time.Clock.fixed(
                Instant.parse("2027-06-05T12:00:00Z"), java.time.ZoneOffset.UTC);
        ReadProjectionService service = new ReadProjectionService(template, mapper, fixedClock);

        UUID carerId = UUID.randomUUID();
        UUID pastOpenId = UUID.randomUUID();
        UUID futureOpenId = UUID.randomUUID();
        UUID pastBookedId = UUID.randomUUID();

        EligibleShiftDto pastOpen = new EligibleShiftDto(pastOpenId, ORG_A, FAC_1, null, "DAY",
                Instant.parse("2027-06-04T08:00:00Z"), Instant.parse("2027-06-04T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 2.0);
        EligibleShiftDto futureOpen = new EligibleShiftDto(futureOpenId, ORG_A, FAC_1, null, "DAY",
                Instant.parse("2027-06-06T08:00:00Z"), Instant.parse("2027-06-06T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "OPEN", 2.0);
        EligibleShiftDto pastBooked = new EligibleShiftDto(pastBookedId, ORG_A, FAC_1, null, "DAY",
                Instant.parse("2027-06-04T08:00:00Z"), Instant.parse("2027-06-04T16:00:00Z"),
                "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), "BOOKED", 2.0);

        when(valueOps.get(ProjectionRedisKeys.carerData(carerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(carerId))).thenReturn(Map.of(
                pastOpenId.toString(), mapper.writeValueAsString(pastOpen),
                futureOpenId.toString(), mapper.writeValueAsString(futureOpen),
                pastBookedId.toString(), mapper.writeValueAsString(pastBooked)
        ));

        List<EligibleShiftDto> carerShifts = service.getEligibleShiftsForCarer(orgAdmin(ORG_A), carerId);
        assertEquals(2, carerShifts.size());
        assertTrue(carerShifts.stream().noneMatch(s -> pastOpenId.equals(s.getBookingId())),
                "Past OPEN shifts must not appear in carer feeds");
        assertTrue(carerShifts.stream().anyMatch(s -> futureOpenId.equals(s.getBookingId())));
        assertTrue(carerShifts.stream().anyMatch(s -> pastBookedId.equals(s.getBookingId())));

        // Past OPEN shift also returns 0 eligible carers on shift feed
        EligibleCarerDto eligibleCarer = new EligibleCarerDto(carerId, ORG_A, "Synthetic", "Nurse",
                "London", "RN", List.of("BLS"), 50, 2.0, true);
        when(valueOps.get(ProjectionRedisKeys.bookingData(pastOpenId)))
                .thenReturn(mapper.writeValueAsString(Map.of(
                        "organisationId", ORG_A,
                        "facilityId", FAC_1,
                        "status", "OPEN",
                        "endTime", "2027-06-04T16:00:00Z")));
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(pastOpenId)))
                .thenReturn(Map.of(carerId.toString(), mapper.writeValueAsString(eligibleCarer)));
        assertTrue(service.getEligibleCarersForShift(orgAdmin(ORG_A), pastOpenId).isEmpty(),
                "Past OPEN shift must return 0 eligible carers");

        // Legacy pre-#29 zone-less Redis payloads parse cleanly as UTC instead of returning 500
        UUID legacyCarerId = UUID.randomUUID();
        UUID legacyShiftId = UUID.randomUUID();
        String legacyShiftJson = """
                {
                  "bookingId": "%s",
                  "organisationId": "%s",
                  "facilityId": "%s",
                  "shift": "DAY",
                  "startTime": "2027-06-06T08:00:00",
                  "endTime": "2027-06-06T16:00:00",
                  "grade": "RN",
                  "hourlyRate": 35.00,
                  "location": "London",
                  "status": "OPEN",
                  "distanceMiles": 1.0
                }
                """.formatted(legacyShiftId, ORG_A, FAC_1);
        when(valueOps.get(ProjectionRedisKeys.carerData(legacyCarerId)))
                .thenReturn(mapper.writeValueAsString(Map.of("organisationId", ORG_A)));
        when(hashOps.entries(ProjectionRedisKeys.availableShiftsForCarer(legacyCarerId)))
                .thenReturn(Map.of(legacyShiftId.toString(), legacyShiftJson));
        List<EligibleShiftDto> legacyResult = service.getEligibleShiftsForCarer(orgAdmin(ORG_A), legacyCarerId);
        assertEquals(1, legacyResult.size());
        assertEquals(Instant.parse("2027-06-06T08:00:00Z"), legacyResult.getFirst().getStartTime());
        assertEquals(Instant.parse("2027-06-06T16:00:00Z"), legacyResult.getFirst().getEndTime());

        // Legacy zone-less past BookingData.endTime is also filtered as expired UTC
        UUID legacyPastBookingId = UUID.randomUUID();
        when(valueOps.get(ProjectionRedisKeys.bookingData(legacyPastBookingId)))
                .thenReturn(mapper.writeValueAsString(Map.of(
                        "organisationId", ORG_A,
                        "facilityId", FAC_1,
                        "status", "OPEN",
                        "endTime", "2027-06-04T16:00:00")));
        when(hashOps.entries(ProjectionRedisKeys.eligibleCarersForShift(legacyPastBookingId)))
                .thenReturn(Map.of(carerId.toString(), mapper.writeValueAsString(eligibleCarer)));
        assertTrue(service.getEligibleCarersForShift(orgAdmin(ORG_A), legacyPastBookingId).isEmpty());
    }
}
