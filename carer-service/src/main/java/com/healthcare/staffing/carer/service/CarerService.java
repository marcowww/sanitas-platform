package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.domain.CarerAvailabilityBlock;
import com.healthcare.staffing.carer.domain.CarerIdempotencyRecord;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerIdempotencyRecordRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(timeout = 4)
public class CarerService {

    private final CarerRepository carerRepository;
    private final CarerAvailabilityBlockRepository availabilityBlockRepository;
    private final CarerIdempotencyRecordRepository idempotencyRecordRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final int maxTravelDistanceLimit;

    public static final int DEFAULT_MAX_TRAVEL_DISTANCE_LIMIT = 250;
    private static final String CARER_EVENTS_TOPIC = "carer-events";
    private static final String OPERATION_BLOCK = "BLOCK";
    private static final String OPERATION_UNBLOCK = "UNBLOCK";
    private static final String IDEMPOTENCY_CONFLICT_MESSAGE =
            "Idempotency-Key was already used with different request parameters";

    public CarerService(CarerRepository carerRepository,
                       CarerAvailabilityBlockRepository availabilityBlockRepository,
                       CarerIdempotencyRecordRepository idempotencyRecordRepository,
                       KafkaTemplate<String, Object> kafkaTemplate) {
        this(carerRepository, availabilityBlockRepository, idempotencyRecordRepository,
                kafkaTemplate, DEFAULT_MAX_TRAVEL_DISTANCE_LIMIT);
    }

    @Autowired
    public CarerService(CarerRepository carerRepository,
                       CarerAvailabilityBlockRepository availabilityBlockRepository,
                       CarerIdempotencyRecordRepository idempotencyRecordRepository,
                       KafkaTemplate<String, Object> kafkaTemplate,
                       @Value("${sanitas.carer.max-travel-distance-limit:" + DEFAULT_MAX_TRAVEL_DISTANCE_LIMIT + "}")
                       int maxTravelDistanceLimit) {
        if (maxTravelDistanceLimit <= 0) {
            throw new IllegalArgumentException("sanitas.carer.max-travel-distance-limit must be positive");
        }
        this.carerRepository = carerRepository;
        this.availabilityBlockRepository = availabilityBlockRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.maxTravelDistanceLimit = maxTravelDistanceLimit;
    }

    public Carer createCarer(
            SanitasPrincipal principal,
            UUID requestedOrganisationId,
            String firstName,
            String lastName,
            String email,
            String phone,
            String location,
            String grade,
            List<String> qualifications,
            String visaStatus,
            Integer maxTravelDistance) {
        Objects.requireNonNull(principal, "principal must not be null");
        UUID organisationId = principal.resolveOrganisationIdForWrite(requestedOrganisationId);
        principal.requireCanManageOrganisation(organisationId);
        String actor = principal.auditActor();

        validateMaxTravelDistance(maxTravelDistance);

        List<String> mutableQualifications = qualifications == null ? null : new ArrayList<>(qualifications);
        Carer carer = new Carer(
                organisationId,
                firstName,
                lastName,
                email,
                phone,
                location,
                grade,
                mutableQualifications,
                visaStatus,
                maxTravelDistance,
                actor);

        Carer savedCarer = carerRepository.saveAndFlush(carer);

        // Emit NewCarer event carrying tenancy and authenticated actor
        NewCarer event = new NewCarer(
                savedCarer.getId(),
                organisationId,
                firstName,
                lastName,
                email,
                phone,
                location,
                grade,
                qualifications,
                visaStatus,
                maxTravelDistance,
                actor);

        kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);

        return savedCarer;
    }

    public Carer updateCarer(
            SanitasPrincipal principal, UUID carerId, CarerUpdates updates, String updateReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (updates == null) {
            throw new DomainValidationException("updates must not be null");
        }
        String actor = principal.auditActor();

        // Fail fast before DB lookup if a CARER targets another carer or attempts to self-edit
        // admin-verified credential or status fields (PF-33 / #25). Carers may update their own
        // travel preference (maxTravelDistance) within the configured SaaS admin ceiling.
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            principal.requireCanInitiateCarerOperation(carerId);
            if (updates.getStatus() != null) {
                throw new DomainForbiddenException("Carer is not permitted to modify their own status");
            }
            if (updates.getGrade() != null) {
                throw new DomainForbiddenException("Carer is not permitted to modify their own grade");
            }
            if (updates.getQualifications() != null) {
                throw new DomainForbiddenException("Carer is not permitted to modify their own qualifications");
            }
            if (updates.getVisaStatus() != null) {
                throw new DomainForbiddenException("Carer is not permitted to modify their own visaStatus");
            }
        } else {
            principal.requireOrgId();
            if (principal.isFacilityManager() && !principal.isOrgAdmin()) {
                principal.requireFacilityIds();
            }
        }

        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());

        Map<String, Object> changedFields = new HashMap<>();

        if (updates.getFirstName() != null && !updates.getFirstName().equals(carer.getFirstName())) {
            changedFields.put("firstName", changeEntry(carer.getFirstName(), updates.getFirstName()));
            carer.setFirstName(updates.getFirstName());
        }

        if (updates.getLastName() != null && !updates.getLastName().equals(carer.getLastName())) {
            changedFields.put("lastName", changeEntry(carer.getLastName(), updates.getLastName()));
            carer.setLastName(updates.getLastName());
        }

        if (updates.getEmail() != null && !updates.getEmail().equals(carer.getEmail())) {
            changedFields.put("email", changeEntry(carer.getEmail(), updates.getEmail()));
            carer.setEmail(updates.getEmail());
        }

        if (updates.getPhone() != null && !updates.getPhone().equals(carer.getPhone())) {
            changedFields.put("phone", changeEntry(carer.getPhone(), updates.getPhone()));
            carer.setPhone(updates.getPhone());
        }

        if (updates.getLocation() != null && !updates.getLocation().equals(carer.getLocation())) {
            changedFields.put("location", changeEntry(carer.getLocation(), updates.getLocation()));
            carer.setLocation(updates.getLocation());
        }

        if (updates.getGrade() != null && !updates.getGrade().equals(carer.getGrade())) {
            changedFields.put("grade", changeEntry(carer.getGrade(), updates.getGrade()));
            carer.setGrade(updates.getGrade());
        }

        if (updates.getQualifications() != null
                && !Objects.equals(updates.getQualifications(), carer.getQualifications())) {
            List<String> oldQualifications = carer.getQualifications() == null
                    ? null : List.copyOf(carer.getQualifications());
            List<String> newQualifications = List.copyOf(updates.getQualifications());
            changedFields.put("qualifications", changeEntry(oldQualifications, newQualifications));
            carer.setQualifications(new ArrayList<>(newQualifications));
        }

        if (updates.getVisaStatus() != null && !updates.getVisaStatus().equals(carer.getVisaStatus())) {
            changedFields.put("visaStatus", changeEntry(carer.getVisaStatus(), updates.getVisaStatus()));
            carer.setVisaStatus(updates.getVisaStatus());
        }

        if (updates.getMaxTravelDistance() != null) {
            validateMaxTravelDistance(updates.getMaxTravelDistance());
            if (!Objects.equals(updates.getMaxTravelDistance(), carer.getMaxTravelDistance())) {
                changedFields.put("maxTravelDistance",
                        changeEntry(carer.getMaxTravelDistance(), updates.getMaxTravelDistance()));
                carer.setMaxTravelDistance(updates.getMaxTravelDistance());
            }
        }

        if (updates.getStatus() != null && updates.getStatus() != carer.getStatus()) {
            String oldStatus = carer.getStatus() != null ? carer.getStatus().name() : null;
            changedFields.put("status", changeEntry(oldStatus, updates.getStatus().name()));
            carer.setStatus(updates.getStatus());
        }

        if (!changedFields.isEmpty()) {
            carer.setUpdatedBy(actor);
            Carer savedCarer = carerRepository.saveAndFlush(carer);

            // Emit CarerUpdated event with authenticated actor
            CarerUpdated event = new CarerUpdated(
                    carerId, changedFields, updateReason != null ? updateReason : "", actor);
            kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);

            return savedCarer;
        }

        return carer;
    }

    public Carer updateCarerStatus(
            SanitasPrincipal principal, UUID carerId, Carer.CarerStatus newStatus, String reason) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (newStatus == null) {
            throw new DomainValidationException("status is required");
        }
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only organisation admins or facility managers can change carer status");
        }
        CarerUpdates updates = new CarerUpdates();
        updates.setStatus(newStatus);
        return updateCarer(principal, carerId, updates, reason);
    }

    @Transactional(readOnly = true)
    public Carer getCarer(SanitasPrincipal principal, UUID carerId) {
        Objects.requireNonNull(principal, "principal must not be null");
        failFastIfUnauthorisedCarerSelfAccess(principal, carerId);
        Carer carer = carerRepository.findById(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));
        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());
        return carer;
    }

    @Transactional(readOnly = true)
    public PageResponse<CarerResponse> getCarers(SanitasPrincipal principal, int page, int size) {
        Objects.requireNonNull(principal, "principal must not be null");
        PageResponse.validatePagination(page, size);
        UUID orgId = principal.requireOrgId();
        principal.requireCanManageOrganisation(orgId);

        Page<Carer> result = carerRepository.findByOrganisationId(
                orgId,
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.ASC, "id"))));
        List<CarerResponse> items = result.getContent().stream()
                .map(CarerResponse::from)
                .toList();
        return new PageResponse<>(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast());
    }

    // Availability blocking methods for orchestration
    public void blockAvailability(
            SanitasPrincipal principal,
            UUID carerId,
            LocalDateTime startTime,
            LocalDateTime endTime,
            UUID bookingId) {
        blockAvailability(principal, carerId, startTime, endTime, bookingId, null);
    }

    public void blockAvailability(
            SanitasPrincipal principal,
            UUID carerId,
            LocalDateTime startTime,
            LocalDateTime endTime,
            UUID bookingId,
            String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new DomainValidationException("endTime must be after startTime");
        }
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String actor = principal.auditActor();

        // Fail fast before DB lock if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        // Lock carer row first to serialize concurrent retries with the same key and overlap checks
        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());

        String fingerprint = OPERATION_BLOCK + ":" + carerId + ":" + bookingId + ":" + startTime + ":" + endTime;
        if (idempotencyKey != null) {
            Optional<CarerIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (existing.get().matches(OPERATION_BLOCK, carerId, bookingId, fingerprint)) {
                    return;
                }
                throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
            }
        }

        if (!carer.isActive()) {
            throw new DomainConflictException(
                    "Carer is not active and cannot be assigned (current status: " + carer.getStatus() + ")");
        }

        // Check for overlapping blocks
        List<CarerAvailabilityBlock> overlapping = availabilityBlockRepository
                .findOverlappingBlocks(carerId, startTime, endTime);

        if (!overlapping.isEmpty()) {
            throw new DomainConflictException("Carer has overlapping availability blocks during this time");
        }

        // Create new block with unspoofable authenticated actor
        CarerAvailabilityBlock block = new CarerAvailabilityBlock(
                carerId, bookingId, startTime, endTime, actor);

        availabilityBlockRepository.saveAndFlush(block);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new CarerIdempotencyRecord(idempotencyKey, OPERATION_BLOCK, carerId, bookingId, fingerprint));
        }
    }

    public void unblockAvailability(SanitasPrincipal principal, UUID carerId, UUID bookingId) {
        unblockAvailability(principal, carerId, bookingId, null);
    }

    public void unblockAvailability(
            SanitasPrincipal principal, UUID carerId, UUID bookingId, String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        principal.auditActor();

        // Fail fast before DB lock if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        // Verify carer exists (unblocking remains permitted for INACTIVE/SUSPENDED carers on pullout/cancellation)
        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());

        String fingerprint = OPERATION_UNBLOCK + ":" + carerId + ":" + bookingId;
        if (idempotencyKey != null) {
            Optional<CarerIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (existing.get().matches(OPERATION_UNBLOCK, carerId, bookingId, fingerprint)) {
                    return;
                }
                throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
            }
        }

        // Find and remove the block
        Optional<CarerAvailabilityBlock> blockOpt = availabilityBlockRepository
                .findByCarerIdAndBookingId(carerId, bookingId);

        if (blockOpt.isEmpty()) {
            throw new ResourceNotFoundException("No availability block found for carer " + carerId + " and booking " + bookingId);
        }

        availabilityBlockRepository.delete(blockOpt.get());
        availabilityBlockRepository.flush();

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new CarerIdempotencyRecord(idempotencyKey, OPERATION_UNBLOCK, carerId, bookingId, fingerprint));
        }
    }

    @Transactional(readOnly = true)
    public List<CarerAvailabilityBlock> getCarerAvailabilityBlocks(SanitasPrincipal principal, UUID carerId) {
        Objects.requireNonNull(principal, "principal must not be null");
        failFastIfUnauthorisedCarerSelfAccess(principal, carerId);
        Carer carer = carerRepository.findById(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));
        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());
        return availabilityBlockRepository.findByCarerId(carerId);
    }

    private static void failFastIfUnauthorisedCarerSelfAccess(SanitasPrincipal principal, UUID carerId) {
        if (!principal.isSystemReconciler() && !principal.isOrgAdmin() && !principal.isFacilityManager()) {
            principal.requireOrgId();
            if (!principal.isCarer() || !principal.requireCarerId().equals(carerId)) {
                throw new DomainForbiddenException("Carer caller can only access their own record");
            }
        }
    }

    private void validateMaxTravelDistance(Integer maxTravelDistance) {
        if (maxTravelDistance == null) {
            return;
        }
        if (maxTravelDistance < 0) {
            throw new DomainValidationException("maxTravelDistance must be non-negative");
        }
        if (maxTravelDistance > maxTravelDistanceLimit) {
            throw new DomainValidationException(
                    "maxTravelDistance must not exceed " + maxTravelDistanceLimit);
        }
    }

    private static Map<String, Object> changeEntry(Object oldValue, Object newValue) {
        Map<String, Object> entry = new HashMap<>();
        entry.put("old", oldValue);
        entry.put("new", newValue);
        return entry;
    }
}
