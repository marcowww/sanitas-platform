package com.healthcare.staffing.readapi.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class ReadProjectionService {

    private static final Logger log = LoggerFactory.getLogger(ReadProjectionService.class);

    private static final Comparator<EligibleShiftDto> DEFAULT_SHIFT_ORDER = Comparator
            .comparing(EligibleShiftDto::getStartTime, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EligibleShiftDto::getBookingId, Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<EligibleShiftDto> DISTANCE_SHIFT_ORDER = Comparator
            .comparing(EligibleShiftDto::getDistanceMiles, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(DEFAULT_SHIFT_ORDER);

    private static final Comparator<EligibleCarerDto> DEFAULT_CARER_ORDER = Comparator
            .comparing(EligibleCarerDto::getLastName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(EligibleCarerDto::getFirstName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(EligibleCarerDto::getCarerId, Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<EligibleCarerDto> DISTANCE_CARER_ORDER = Comparator
            .comparing(EligibleCarerDto::getDistanceMiles, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(DEFAULT_CARER_ORDER);

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public ReadProjectionService(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, Clock.systemUTC());
    }

    public ReadProjectionService(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Verifies Redis connectivity by executing a real {@code PING} command (RM-23 / #36).
     */
    public boolean isRedisHealthy() {
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) connection -> connection.ping());
            return "PONG".equalsIgnoreCase(pong);
        } catch (RuntimeException ex) {
            log.warn("Read API Redis health check failed: {}", ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Retrieves eligible shifts for a specific carer, enforcing caller tenancy and carer self-scoping.
     * Distinguishes a missing projection ({@link ResourceNotFoundException} -> HTTP 404) from a known
     * carer with zero eligible shifts (empty list -> HTTP 200) (RM-23 / #36).
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarer(SanitasPrincipal principal, UUID carerId) {
        Objects.requireNonNull(principal, "principal must not be null");
        authorizeCarerProjectionRequest(principal, carerId);

        CarerScope carerScope = loadCarerScope(carerId);
        List<EligibleShiftDto> rawShifts = loadRawEligibleShiftsForCarer(carerId);
        if (carerScope != null) {
            principal.requireCanAccessCarerRecord(carerId, carerScope.organisationId());
        } else if (!rawShifts.isEmpty()) {
            throw new DownstreamServiceException(
                    "Projection ownership metadata is temporarily unavailable; please retry after projection rebuild",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null);
        } else {
            throw new ResourceNotFoundException("Carer projection not found: " + carerId);
        }

        Instant now = Instant.now(clock);
        return filterShiftsForPrincipal(principal, rawShifts).stream()
                .filter(shift -> !isExpiredOpenShift(shift.getStatus(), shift.getEndTime(), now))
                .sorted(DEFAULT_SHIFT_ORDER)
                .toList();
    }

    /**
     * Retrieves a bounded page of eligible shifts for a carer with optional distance filtering and sorting.
     */
    public PageResponse<EligibleShiftDto> getEligibleShiftsForCarerPage(
            SanitasPrincipal principal,
            UUID carerId,
            Double maxDistanceMiles,
            boolean sortByDistance,
            int page,
            int size) {
        PageResponse.validatePagination(page, size);
        List<EligibleShiftDto> shifts = getEligibleShiftsForCarer(principal, carerId);
        if (maxDistanceMiles != null) {
            shifts = shifts.stream()
                    .filter(shift -> shift.getDistanceMiles() != null && shift.getDistanceMiles() <= maxDistanceMiles)
                    .toList();
        }
        if (sortByDistance) {
            shifts = shifts.stream()
                    .sorted(DISTANCE_SHIFT_ORDER)
                    .toList();
        }
        return PageResponse.slice(shifts, page, size);
    }

    /**
     * Retrieves eligible carers for a specific shift, enforcing organisation and facility scoping.
     * Distinguishes a missing projection ({@link ResourceNotFoundException} -> HTTP 404) from a known
     * shift with zero eligible carers (empty list -> HTTP 200) (RM-23 / #36).
     */
    public List<EligibleCarerDto> getEligibleCarersForShift(SanitasPrincipal principal, UUID shiftId) {
        Objects.requireNonNull(principal, "principal must not be null");
        UUID callerOrgId = principal.requireOrgId();
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Insufficient permissions to view eligible carers for a shift");
        }
        if (principal.isFacilityManager() && !principal.isOrgAdmin()) {
            principal.requireFacilityIds();
        }

        BookingScope bookingScope = loadBookingScope(shiftId);
        List<EligibleCarerDto> rawCarers = loadRawEligibleCarersForShift(shiftId);
        if (bookingScope != null) {
            principal.requireCanManageFacility(bookingScope.organisationId(), bookingScope.facilityId());
        } else if (!rawCarers.isEmpty()) {
            throw new DownstreamServiceException(
                    "Projection ownership metadata is temporarily unavailable; please retry after projection rebuild",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null);
        } else {
            throw new ResourceNotFoundException("Shift projection not found: " + shiftId);
        }

        if (isExpiredOpenShift(bookingScope.status(), bookingScope.endTime(), Instant.now(clock))) {
            return List.of();
        }

        return rawCarers.stream()
                .filter(carer -> callerOrgId.equals(carer.getOrganisationId()))
                .sorted(DEFAULT_CARER_ORDER)
                .toList();
    }

    /**
     * Retrieves a bounded page of eligible carers for a shift with optional distance filtering and sorting.
     */
    public PageResponse<EligibleCarerDto> getEligibleCarersForShiftPage(
            SanitasPrincipal principal,
            UUID shiftId,
            Double maxDistanceMiles,
            boolean sortByDistance,
            int page,
            int size) {
        PageResponse.validatePagination(page, size);
        List<EligibleCarerDto> carers = getEligibleCarersForShift(principal, shiftId);
        if (maxDistanceMiles != null) {
            carers = carers.stream()
                    .filter(carer -> carer.getDistanceMiles() != null && carer.getDistanceMiles() <= maxDistanceMiles)
                    .toList();
        }
        if (sortByDistance) {
            carers = carers.stream()
                    .sorted(DISTANCE_CARER_ORDER)
                    .toList();
        }
        return PageResponse.slice(carers, page, size);
    }

    /**
     * Checks if a specific carer-shift combination exists in scoped projections.
     * Fails with HTTP 404 when either the carer or shift projection does not exist.
     */
    public boolean isCarerEligibleForShift(SanitasPrincipal principal, UUID carerId, UUID shiftId) {
        Objects.requireNonNull(principal, "principal must not be null");
        authorizeCarerProjectionRequest(principal, carerId);

        BookingScope bookingScope = loadBookingScope(shiftId);
        if (bookingScope != null) {
            if (principal.isOrgAdmin() || principal.isFacilityManager()) {
                principal.requireCanManageFacility(bookingScope.organisationId(), bookingScope.facilityId());
            } else if (!principal.requireOrgId().equals(bookingScope.organisationId())) {
                throw new DomainForbiddenException("Caller is not authorised for this shift's organisation");
            }
        } else if (!loadRawEligibleCarersForShift(shiftId).isEmpty()) {
            throw new DownstreamServiceException(
                    "Projection ownership metadata is temporarily unavailable; please retry after projection rebuild",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null);
        } else {
            throw new ResourceNotFoundException("Shift projection not found: " + shiftId);
        }

        List<EligibleShiftDto> eligibleShifts = getEligibleShiftsForCarer(principal, carerId);
        return eligibleShifts.stream().anyMatch(shift -> shiftId.equals(shift.getBookingId()));
    }

    /**
     * Gets the count of eligible shifts for a carer within the caller's authorised scope.
     */
    public long getEligibleShiftsCount(SanitasPrincipal principal, UUID carerId) {
        return getEligibleShiftsForCarer(principal, carerId).size();
    }

    /**
     * Gets the count of eligible carers for a shift within the caller's authorised scope.
     */
    public long getEligibleCarersCount(SanitasPrincipal principal, UUID shiftId) {
        return getEligibleCarersForShift(principal, shiftId).size();
    }

    /**
     * Filters scoped eligible shifts by location.
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarerByLocation(
            SanitasPrincipal principal, UUID carerId, String location) {
        return getEligibleShiftsForCarer(principal, carerId).stream()
                .filter(shift -> location.equals(shift.getLocation()))
                .toList();
    }

    /**
     * Paginates scoped eligible shifts filtered by location.
     */
    public PageResponse<EligibleShiftDto> getEligibleShiftsForCarerByLocationPage(
            SanitasPrincipal principal, UUID carerId, String location, int page, int size) {
        PageResponse.validatePagination(page, size);
        return PageResponse.slice(getEligibleShiftsForCarerByLocation(principal, carerId, location), page, size);
    }

    /**
     * Filters scoped eligible carers by grade.
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftByGrade(
            SanitasPrincipal principal, UUID shiftId, String grade) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .filter(carer -> grade.equals(carer.getGrade()))
                .toList();
    }

    /**
     * Paginates scoped eligible carers filtered by grade.
     */
    public PageResponse<EligibleCarerDto> getEligibleCarersForShiftByGradePage(
            SanitasPrincipal principal, UUID shiftId, String grade, int page, int size) {
        PageResponse.validatePagination(page, size);
        return PageResponse.slice(getEligibleCarersForShiftByGrade(principal, shiftId, grade), page, size);
    }

    /**
     * Filters scoped eligible shifts by maximum distance in statute miles.
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarerWithinDistance(
            SanitasPrincipal principal, UUID carerId, double maxDistanceMiles) {
        return getEligibleShiftsForCarer(principal, carerId).stream()
                .filter(shift -> shift.getDistanceMiles() != null && shift.getDistanceMiles() <= maxDistanceMiles)
                .toList();
    }

    /**
     * Filters scoped eligible carers by maximum distance in statute miles.
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftWithinDistance(
            SanitasPrincipal principal, UUID shiftId, double maxDistanceMiles) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .filter(carer -> carer.getDistanceMiles() != null && carer.getDistanceMiles() <= maxDistanceMiles)
                .toList();
    }

    /**
     * Sorts scoped eligible shifts by distance in statute miles (ascending, nulls last).
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarerSortedByDistance(SanitasPrincipal principal, UUID carerId) {
        return getEligibleShiftsForCarer(principal, carerId).stream()
                .sorted(DISTANCE_SHIFT_ORDER)
                .toList();
    }

    /**
     * Sorts scoped eligible carers by distance in statute miles (ascending, nulls last).
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftSortedByDistance(SanitasPrincipal principal, UUID shiftId) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .sorted(DISTANCE_CARER_ORDER)
                .toList();
    }

    private void authorizeCarerProjectionRequest(SanitasPrincipal principal, UUID carerId) {
        principal.requireOrgId();
        if (principal.isOrgAdmin()) {
            return;
        }
        if (principal.isFacilityManager()) {
            principal.requireFacilityIds();
            return;
        }
        if (principal.isCarer()) {
            if (!principal.requireCarerId().equals(carerId)) {
                throw new DomainForbiddenException("Carer can only view their own eligible shift feed");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to view carer projections");
    }

    private static List<EligibleShiftDto> filterShiftsForPrincipal(
            SanitasPrincipal principal, List<EligibleShiftDto> shifts) {
        UUID callerOrgId = principal.requireOrgId();
        boolean restrictFacilities = principal.isFacilityManager() && !principal.isOrgAdmin();
        Set<UUID> allowedFacilities = restrictFacilities ? principal.requireFacilityIds() : Set.of();

        return shifts.stream()
                .filter(shift -> callerOrgId.equals(shift.getOrganisationId()))
                .filter(shift -> !restrictFacilities
                        || (shift.getFacilityId() != null && allowedFacilities.contains(shift.getFacilityId())))
                .toList();
    }

    private List<EligibleShiftDto> loadRawEligibleShiftsForCarer(UUID carerId) {
        Map<Object, Object> entries = redisTemplate.opsForHash()
                .entries(ProjectionRedisKeys.availableShiftsForCarer(carerId));
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<EligibleShiftDto> shifts = new ArrayList<>(entries.size());
        for (Object value : entries.values()) {
            if (value instanceof String jsonValue) {
                try {
                    shifts.add(objectMapper.readValue(jsonValue, EligibleShiftDto.class));
                } catch (JacksonException e) {
                    throw new RuntimeException("Failed to deserialize eligible shifts for carer: " + carerId, e);
                }
            }
        }
        return shifts;
    }

    private List<EligibleCarerDto> loadRawEligibleCarersForShift(UUID shiftId) {
        Map<Object, Object> entries = redisTemplate.opsForHash()
                .entries(ProjectionRedisKeys.eligibleCarersForShift(shiftId));
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<EligibleCarerDto> carers = new ArrayList<>(entries.size());
        for (Object value : entries.values()) {
            if (value instanceof String jsonValue) {
                try {
                    carers.add(objectMapper.readValue(jsonValue, EligibleCarerDto.class));
                } catch (JacksonException e) {
                    throw new RuntimeException("Failed to deserialize eligible carers for shift: " + shiftId, e);
                }
            }
        }
        return carers;
    }

    private CarerScope loadCarerScope(UUID carerId) {
        String jsonValue = redisTemplate.opsForValue().get(ProjectionRedisKeys.carerData(carerId));
        if (jsonValue == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(jsonValue);
            UUID orgId = parseUuidNode(root.get("organisationId"));
            return new CarerScope(orgId);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize carer ownership metadata: " + carerId, e);
        }
    }

    private BookingScope loadBookingScope(UUID shiftId) {
        String jsonValue = redisTemplate.opsForValue().get(ProjectionRedisKeys.bookingData(shiftId));
        if (jsonValue == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(jsonValue);
            UUID orgId = parseUuidNode(root.get("organisationId"));
            UUID facilityId = parseUuidNode(root.get("facilityId"));
            String status = parseTextNode(root.get("status"));
            Instant endTime = parseInstantNode(root.get("endTime"));
            return new BookingScope(orgId, facilityId, status, endTime);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize shift ownership metadata: " + shiftId, e);
        }
    }

    private static boolean isExpiredOpenShift(String status, Instant endTime, Instant now) {
        return "OPEN".equals(status) && endTime != null && !endTime.isAfter(now);
    }

    private static String parseTextNode(JsonNode node) {
        if (node == null || node.isNull() || !node.isString()) {
            return null;
        }
        String raw = node.asString().trim();
        return raw.isEmpty() ? null : raw;
    }

    private static Instant parseInstantNode(JsonNode node) {
        String raw = parseTextNode(node);
        if (raw == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(raw).toInstant(ZoneOffset.UTC);
            } catch (DateTimeParseException e) {
                return null;
            }
        }
    }

    private static UUID parseUuidNode(JsonNode node) {
        if (node == null || node.isNull() || !node.isString()) {
            return null;
        }
        String raw = node.asString().trim();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            UUID parsed = UUID.fromString(raw);
            return SanitasPrincipal.LEGACY_UNSCOPED_TENANT_ID.equals(parsed) ? null : parsed;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private record CarerScope(UUID organisationId) {
    }

    private record BookingScope(UUID organisationId, UUID facilityId, String status, Instant endTime) {
    }
}
