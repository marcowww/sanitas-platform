package com.healthcare.staffing.carer.controller;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.dto.CarerAvailabilityBlockResponse;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.service.CarerService;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import com.healthcare.staffing.shared.util.StrictInstantDeserializer;
import com.healthcare.staffing.shared.util.StrictIntegerDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/carers")
public class CarerController {

    private final CarerService carerService;

    @Autowired
    public CarerController(CarerService carerService) {
        this.carerService = carerService;
    }

    @PostMapping
    public ResponseEntity<CarerResponse> createCarer(
            Authentication authentication,
            @Valid @RequestBody CreateCarerRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Carer carer = carerService.createCarer(
                principal,
                request.getOrganisationId(),
                request.getFirstName(),
                request.getLastName(),
                request.getEmail(),
                request.getPhone(),
                request.getLocation(),
                request.getLatitude(),
                request.getLongitude(),
                request.getGrade(),
                request.getQualifications(),
                request.getVisaStatus(),
                request.getMaxTravelDistance());

        return ResponseEntity.status(HttpStatus.CREATED).body(CarerResponse.from(carer));
    }

    @PutMapping("/{carerId}")
    public ResponseEntity<CarerResponse> updateCarer(
            Authentication authentication,
            @PathVariable UUID carerId,
            @Valid @RequestBody UpdateCarerRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Carer carer = carerService.updateCarer(principal, carerId, request.getUpdates(), request.getUpdateReason());
        return ResponseEntity.ok(CarerResponse.from(carer));
    }

    @PutMapping("/{carerId}/status")
    public ResponseEntity<CarerResponse> updateCarerStatus(
            Authentication authentication,
            @PathVariable UUID carerId,
            @Valid @RequestBody UpdateCarerStatusRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Carer carer = carerService.updateCarerStatus(principal, carerId, request.getStatus(), request.getReason());
        return ResponseEntity.ok(CarerResponse.from(carer));
    }

    @GetMapping("/{carerId}")
    public ResponseEntity<CarerResponse> getCarer(
            Authentication authentication,
            @PathVariable UUID carerId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        Carer carer = carerService.getCarer(principal, carerId);
        return ResponseEntity.ok(CarerResponse.from(carer));
    }

    @GetMapping
    public ResponseEntity<PageResponse<CarerResponse>> getAllCarers(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        PageResponse<CarerResponse> carers = carerService.getCarers(principal, page, size);
        return ResponseEntity.ok(carers);
    }

    @DeleteMapping("/{carerId}")
    public ResponseEntity<Void> deleteCarer(
            Authentication authentication,
            @PathVariable UUID carerId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        carerService.deleteCarer(principal, carerId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{carerId}/availability/block")
    public ResponseEntity<Void> blockAvailability(
            Authentication authentication,
            @PathVariable UUID carerId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @RequestHeader(value = IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, required = false) String blockToken,
            @Valid @RequestBody BlockAvailabilityRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        String normalizedKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        String normalizedToken = IdempotencyKeys.normalizeOptionalAssignmentToken(blockToken);
        carerService.blockAvailability(
                principal, carerId, request.getStartTime(), request.getEndTime(), request.getBookingId(),
                normalizedKey, normalizedToken);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{carerId}/availability/unblock")
    public ResponseEntity<Void> unblockAvailability(
            Authentication authentication,
            @PathVariable UUID carerId,
            @RequestHeader(value = IdempotencyKeys.HEADER_NAME, required = false) String idempotencyKey,
            @RequestHeader(value = IdempotencyKeys.ASSIGNMENT_TOKEN_HEADER, required = false) String blockToken,
            @Valid @RequestBody UnblockAvailabilityRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        String normalizedKey = IdempotencyKeys.normalizeOptionalStorageKey(idempotencyKey);
        String normalizedToken = IdempotencyKeys.normalizeOptionalAssignmentToken(blockToken);
        carerService.unblockAvailability(principal, carerId, request.getBookingId(), normalizedKey, normalizedToken);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/availability/release")
    public ResponseEntity<ReleaseBlocksResponse> releaseBookingBlocks(
            Authentication authentication,
            @Valid @RequestBody ReleaseBlocksRequest request) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        return ResponseEntity.ok(new ReleaseBlocksResponse(
                carerService.releaseBookingBlocks(principal, request.bookingId())));
    }

    public record ReleaseBlocksRequest(@NotNull(message = "bookingId is required") UUID bookingId) {
    }

    public record ReleaseBlocksResponse(List<UUID> releasedCarerIds) {
    }

    @GetMapping("/{carerId}/availability/blocks")
    public ResponseEntity<List<CarerAvailabilityBlockResponse>> getCarerAvailabilityBlocks(
            Authentication authentication,
            @PathVariable UUID carerId) {
        SanitasPrincipal principal = SanitasPrincipal.fromAuthentication(authentication);
        List<CarerAvailabilityBlockResponse> blocks = carerService.getCarerAvailabilityBlocks(principal, carerId).stream()
                .map(CarerAvailabilityBlockResponse::from)
                .toList();
        return ResponseEntity.ok(blocks);
    }

    // Request DTOs
    public static class CreateCarerRequest {
        /**
         * Optional organisationId; when supplied, must match the authenticated caller's {@code org_id} claim.
         */
        private UUID organisationId;

        @NotBlank(message = "firstName is required")
        @Size(max = 100, message = "firstName must be at most 100 characters")
        private String firstName;

        @NotBlank(message = "lastName is required")
        @Size(max = 100, message = "lastName must be at most 100 characters")
        private String lastName;

        @NotBlank(message = "email is required")
        @Email(message = "email must be a valid email address")
        @Size(max = 255, message = "email must be at most 255 characters")
        private String email;

        @NotBlank(message = "phone is required")
        @Size(max = 50, message = "phone must be at most 50 characters")
        private String phone;

        @NotBlank(message = "location is required")
        @Size(max = 255, message = "location must be at most 255 characters")
        private String location;

        @DecimalMin(value = "-90.0", message = "latitude must be between -90.0 and 90.0")
        @DecimalMax(value = "90.0", message = "latitude must be between -90.0 and 90.0")
        private Double latitude;

        @DecimalMin(value = "-180.0", message = "longitude must be between -180.0 and 180.0")
        @DecimalMax(value = "180.0", message = "longitude must be between -180.0 and 180.0")
        private Double longitude;

        @NotBlank(message = "grade is required")
        @Size(max = 64, message = "grade must be at most 64 characters")
        private String grade;

        @Size(max = 50, message = "qualifications must have at most 50 entries")
        private List<@NotBlank(message = "qualification must not be blank") @Size(max = 100, message = "qualification must be at most 100 characters") String> qualifications;

        @NotBlank(message = "visaStatus is required")
        @Size(max = 64, message = "visaStatus must be at most 64 characters")
        private String visaStatus;

        @Min(value = 0, message = "maxTravelDistance must be non-negative")
        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        private Integer maxTravelDistance;

        @AssertTrue(message = "latitude and longitude must either both be provided or both be omitted")
        public boolean isCoordinatePairValid() {
            return (latitude == null) == (longitude == null);
        }

        // Getters and Setters
        public UUID getOrganisationId() { return organisationId; }
        public void setOrganisationId(UUID organisationId) { this.organisationId = organisationId; }

        public String getFirstName() { return firstName; }
        public void setFirstName(String firstName) { this.firstName = firstName; }

        public String getLastName() { return lastName; }
        public void setLastName(String lastName) { this.lastName = lastName; }

        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }

        public String getPhone() { return phone; }
        public void setPhone(String phone) { this.phone = phone; }

        public String getLocation() { return location; }
        public void setLocation(String location) { this.location = location; }

        public Double getLatitude() { return latitude; }
        public void setLatitude(Double latitude) { this.latitude = latitude; }

        public Double getLongitude() { return longitude; }
        public void setLongitude(Double longitude) { this.longitude = longitude; }

        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }

        public List<String> getQualifications() { return qualifications; }
        public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

        public String getVisaStatus() { return visaStatus; }
        public void setVisaStatus(String visaStatus) { this.visaStatus = visaStatus; }

        public Integer getMaxTravelDistance() { return maxTravelDistance; }
        public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }
    }

    public static class UpdateCarerRequest {
        @NotNull(message = "updates is required")
        @Valid
        private CarerUpdates updates;

        @Size(max = 500, message = "updateReason must be at most 500 characters")
        private String updateReason;

        public CarerUpdates getUpdates() { return updates; }
        public void setUpdates(CarerUpdates updates) { this.updates = updates; }

        public String getUpdateReason() { return updateReason; }
        public void setUpdateReason(String updateReason) { this.updateReason = updateReason; }
    }

    public static class UpdateCarerStatusRequest {
        @NotNull(message = "status is required")
        private Carer.CarerStatus status;

        @Size(max = 500, message = "reason must be at most 500 characters")
        private String reason;

        public Carer.CarerStatus getStatus() { return status; }
        public void setStatus(Carer.CarerStatus status) { this.status = status; }

        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    public static class BlockAvailabilityRequest {
        @NotNull(message = "bookingId is required")
        private UUID bookingId;

        @NotNull(message = "startTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant startTime;

        @NotNull(message = "endTime is required")
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        private Instant endTime;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub} or {@code SYSTEM:<client_id>}) (PF-34 / #26).
         */
        @Size(max = 255, message = "blockedBy must be at most 255 characters")
        private String blockedBy;

        @AssertTrue(message = "endTime must be after startTime")
        public boolean isTimeRangeValid() {
            if (startTime == null || endTime == null) {
                return true;
            }
            return endTime.isAfter(startTime);
        }

        public UUID getBookingId() { return bookingId; }
        public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

        public Instant getStartTime() { return startTime; }
        public void setStartTime(Instant startTime) { this.startTime = startTime; }

        public Instant getEndTime() { return endTime; }
        public void setEndTime(Instant endTime) { this.endTime = endTime; }

        public String getBlockedBy() { return blockedBy; }
        public void setBlockedBy(String blockedBy) { this.blockedBy = blockedBy; }
    }

    public static class UnblockAvailabilityRequest {
        @NotNull(message = "bookingId is required")
        private UUID bookingId;

        /**
         * Optional legacy field kept for backwards compatibility; ignored in favor of the
         * authenticated JWT principal ({@code sub} or {@code SYSTEM:<client_id>}) (PF-34 / #26).
         */
        @Size(max = 255, message = "unblockedBy must be at most 255 characters")
        private String unblockedBy;

        public UUID getBookingId() { return bookingId; }
        public void setBookingId(UUID bookingId) { this.bookingId = bookingId; }

        public String getUnblockedBy() { return unblockedBy; }
        public void setUnblockedBy(String unblockedBy) { this.unblockedBy = unblockedBy; }
    }
}
