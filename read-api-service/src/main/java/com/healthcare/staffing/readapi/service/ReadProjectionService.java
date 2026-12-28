package com.healthcare.staffing.readapi.service;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.projection.ProjectionRedisKeys;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class ReadProjectionService {

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public ReadProjectionService(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Retrieves eligible shifts for a specific carer, enforcing caller tenancy and carer self-scoping.
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarer(SanitasPrincipal principal, UUID carerId) {
        Objects.requireNonNull(principal, "principal must not be null");
        authorizeCarerProjectionRequest(principal, carerId);

        List<EligibleShiftDto> rawShifts = loadRawEligibleShiftsForCarer(carerId);
        CarerScope carerScope = loadCarerScope(carerId);
        if (carerScope != null) {
            principal.requireCanAccessCarerRecord(carerId, carerScope.organisationId());
        } else if (!rawShifts.isEmpty()) {
            throw new DownstreamServiceException(
                    "Projection ownership metadata is temporarily unavailable; please retry after projection rebuild",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null);
        }

        return filterShiftsForPrincipal(principal, rawShifts);
    }

    /**
     * Retrieves eligible carers for a specific shift, enforcing organisation and facility scoping.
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

        List<EligibleCarerDto> rawCarers = loadRawEligibleCarersForShift(shiftId);
        BookingScope bookingScope = loadBookingScope(shiftId);
        if (bookingScope != null) {
            principal.requireCanManageFacility(bookingScope.organisationId(), bookingScope.facilityId());
        } else if (!rawCarers.isEmpty()) {
            throw new DownstreamServiceException(
                    "Projection ownership metadata is temporarily unavailable; please retry after projection rebuild",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    null);
        }

        return rawCarers.stream()
                .filter(carer -> callerOrgId.equals(carer.getOrganisationId()))
                .toList();
    }

    /**
     * Checks if a specific carer-shift combination exists in scoped projections.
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
     * Filters scoped eligible carers by grade.
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftByGrade(
            SanitasPrincipal principal, UUID shiftId, String grade) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .filter(carer -> grade.equals(carer.getGrade()))
                .toList();
    }

    /**
     * Filters scoped eligible shifts by maximum distance.
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarerWithinDistance(
            SanitasPrincipal principal, UUID carerId, double maxDistanceKm) {
        return getEligibleShiftsForCarer(principal, carerId).stream()
                .filter(shift -> shift.getDistanceKm() != null && shift.getDistanceKm() <= maxDistanceKm)
                .toList();
    }

    /**
     * Filters scoped eligible carers by maximum distance.
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftWithinDistance(
            SanitasPrincipal principal, UUID shiftId, double maxDistanceKm) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .filter(carer -> carer.getDistanceKm() != null && carer.getDistanceKm() <= maxDistanceKm)
                .toList();
    }

    /**
     * Sorts scoped eligible shifts by distance (ascending).
     */
    public List<EligibleShiftDto> getEligibleShiftsForCarerSortedByDistance(SanitasPrincipal principal, UUID carerId) {
        return getEligibleShiftsForCarer(principal, carerId).stream()
                .filter(shift -> shift.getDistanceKm() != null)
                .sorted((s1, s2) -> Double.compare(s1.getDistanceKm(), s2.getDistanceKm()))
                .toList();
    }

    /**
     * Sorts scoped eligible carers by distance (ascending).
     */
    public List<EligibleCarerDto> getEligibleCarersForShiftSortedByDistance(SanitasPrincipal principal, UUID shiftId) {
        return getEligibleCarersForShift(principal, shiftId).stream()
                .filter(carer -> carer.getDistanceKm() != null)
                .sorted((c1, c2) -> Double.compare(c1.getDistanceKm(), c2.getDistanceKm()))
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
            return new BookingScope(orgId, facilityId);
        } catch (JacksonException e) {
            throw new RuntimeException("Failed to deserialize shift ownership metadata: " + shiftId, e);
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

    private record BookingScope(UUID organisationId, UUID facilityId) {
    }
}
