package com.healthcare.staffing.readapi.controller;

import com.healthcare.staffing.readapi.service.ReadProjectionService;
import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/read")
public class ReadApiController {

    private final ReadProjectionService readProjectionService;

    @Autowired
    public ReadApiController(ReadProjectionService readProjectionService) {
        this.readProjectionService = readProjectionService;
    }

    /**
     * Get a paginated list of eligible shifts for a carer with optional distance filtering (miles) and sorting.
     */
    @GetMapping("/carer/{carerId}/eligible-shifts")
    public ResponseEntity<PageResponse<EligibleShiftDto>> getEligibleShiftsForCarer(
            Authentication authentication,
            @PathVariable UUID carerId,
            @RequestParam(value = "maxDistance", required = false) Double maxDistance,
            @RequestParam(value = "sortByDistance", defaultValue = "false") boolean sortByDistance,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        if (maxDistance != null) {
            validateMaxDistance(maxDistance);
        }
        PageResponse.validatePagination(page, size);
        return ResponseEntity.ok(readProjectionService.getEligibleShiftsForCarerPage(
                principal, carerId, maxDistance, sortByDistance, page, size));
    }

    /**
     * Get a paginated list of eligible carers for a shift with optional distance filtering (miles) and sorting.
     */
    @GetMapping("/shift/{shiftId}/eligible-carers")
    public ResponseEntity<PageResponse<EligibleCarerDto>> getEligibleCarersForShift(
            Authentication authentication,
            @PathVariable UUID shiftId,
            @RequestParam(value = "maxDistance", required = false) Double maxDistance,
            @RequestParam(value = "sortByDistance", defaultValue = "false") boolean sortByDistance,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        if (maxDistance != null) {
            validateMaxDistance(maxDistance);
        }
        PageResponse.validatePagination(page, size);
        return ResponseEntity.ok(readProjectionService.getEligibleCarersForShiftPage(
                principal, shiftId, maxDistance, sortByDistance, page, size));
    }

    /**
     * Get a paginated list of eligible shifts for a carer filtered by location.
     */
    @GetMapping("/carer/{carerId}/eligible-shifts/location/{location}")
    public ResponseEntity<PageResponse<EligibleShiftDto>> getEligibleShiftsForCarerByLocation(
            Authentication authentication,
            @PathVariable UUID carerId,
            @PathVariable String location,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        validateBoundedFilter(location, "location", 255);
        PageResponse.validatePagination(page, size);
        return ResponseEntity.ok(readProjectionService.getEligibleShiftsForCarerByLocationPage(
                principal, carerId, location, page, size));
    }

    /**
     * Get a paginated list of eligible carers for a shift filtered by grade.
     */
    @GetMapping("/shift/{shiftId}/eligible-carers/grade/{grade}")
    public ResponseEntity<PageResponse<EligibleCarerDto>> getEligibleCarersForShiftByGrade(
            Authentication authentication,
            @PathVariable UUID shiftId,
            @PathVariable String grade,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        validateBoundedFilter(grade, "grade", 64);
        PageResponse.validatePagination(page, size);
        return ResponseEntity.ok(readProjectionService.getEligibleCarersForShiftByGradePage(
                principal, shiftId, grade, page, size));
    }

    /**
     * Check if a specific carer is eligible for a specific shift.
     */
    @GetMapping("/carer/{carerId}/shift/{shiftId}/eligible")
    public ResponseEntity<EligibilityCheckResponse> checkCarerEligibilityForShift(
            Authentication authentication,
            @PathVariable UUID carerId,
            @PathVariable UUID shiftId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        boolean isEligible = readProjectionService.isCarerEligibleForShift(principal, carerId, shiftId);
        return ResponseEntity.ok(new EligibilityCheckResponse(carerId, shiftId, isEligible));
    }

    /**
     * Get count of eligible shifts for a carer.
     */
    @GetMapping("/carer/{carerId}/eligible-shifts/count")
    public ResponseEntity<CountResponse> getEligibleShiftsCount(
            Authentication authentication,
            @PathVariable UUID carerId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        long count = readProjectionService.getEligibleShiftsCount(principal, carerId);
        return ResponseEntity.ok(new CountResponse(count));
    }

    /**
     * Get count of eligible carers for a shift.
     */
    @GetMapping("/shift/{shiftId}/eligible-carers/count")
    public ResponseEntity<CountResponse> getEligibleCarersCount(
            Authentication authentication,
            @PathVariable UUID shiftId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        long count = readProjectionService.getEligibleCarersCount(principal, shiftId);
        return ResponseEntity.ok(new CountResponse(count));
    }

    /**
     * Honest health check backed by a real Redis PING probe (RM-23 / #36).
     * Returns HTTP 200 UP when Redis responds PONG and HTTP 503 DOWN when Redis is unreachable.
     */
    @GetMapping("/health")
    public ResponseEntity<HealthResponse> health() {
        long now = System.currentTimeMillis();
        if (readProjectionService.isRedisHealthy()) {
            return ResponseEntity.ok(new HealthResponse("UP", "UP", now));
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new HealthResponse("DOWN", "DOWN", now));
    }

    private static void validateMaxDistance(Double maxDistance) {
        if (!Double.isFinite(maxDistance) || maxDistance < 0.0) {
            throw new DomainValidationException("maxDistance must be a finite non-negative number");
        }
    }

    private static void validateBoundedFilter(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new DomainValidationException(fieldName + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new DomainValidationException(fieldName + " must be at most " + maxLength + " characters");
        }
    }

    // Response DTOs
    public static class EligibilityCheckResponse {
        private UUID carerId;
        private UUID shiftId;
        private boolean eligible;

        public EligibilityCheckResponse(UUID carerId, UUID shiftId, boolean eligible) {
            this.carerId = carerId;
            this.shiftId = shiftId;
            this.eligible = eligible;
        }

        public UUID getCarerId() { return carerId; }
        public void setCarerId(UUID carerId) { this.carerId = carerId; }

        public UUID getShiftId() { return shiftId; }
        public void setShiftId(UUID shiftId) { this.shiftId = shiftId; }

        public boolean isEligible() { return eligible; }
        public void setEligible(boolean eligible) { this.eligible = eligible; }
    }

    public static class CountResponse {
        private long count;

        public CountResponse(long count) {
            this.count = count;
        }

        public long getCount() { return count; }
        public void setCount(long count) { this.count = count; }
    }

    public static class HealthResponse {
        private String status;
        private String redis;
        private long timestamp;

        public HealthResponse(String status, String redis, long timestamp) {
            this.status = status;
            this.redis = redis;
            this.timestamp = timestamp;
        }

        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }

        public String getRedis() { return redis; }
        public void setRedis(String redis) { this.redis = redis; }

        public long getTimestamp() { return timestamp; }
        public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
    }
}
