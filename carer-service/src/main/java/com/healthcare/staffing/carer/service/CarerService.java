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
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.springframework.beans.factory.annotation.Autowired;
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
    
    private static final String CARER_EVENTS_TOPIC = "carer-events";
    private static final String OPERATION_BLOCK = "BLOCK";
    private static final String OPERATION_UNBLOCK = "UNBLOCK";
    private static final String IDEMPOTENCY_CONFLICT_MESSAGE =
            "Idempotency-Key was already used with different request parameters";

    @Autowired
    public CarerService(CarerRepository carerRepository, 
                       CarerAvailabilityBlockRepository availabilityBlockRepository,
                       CarerIdempotencyRecordRepository idempotencyRecordRepository,
                       KafkaTemplate<String, Object> kafkaTemplate) {
        this.carerRepository = carerRepository;
        this.availabilityBlockRepository = availabilityBlockRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.kafkaTemplate = kafkaTemplate;
    }

    public Carer createCarer(String firstName, String lastName, String email, String phone,
                           String location, String grade, List<String> qualifications,
                           String visaStatus, Integer maxTravelDistance) {
        validateMaxTravelDistance(maxTravelDistance);
        
        List<String> mutableQualifications = qualifications == null ? null : new ArrayList<>(qualifications);
        Carer carer = new Carer(firstName, lastName, email, phone, location, 
                               grade, mutableQualifications, visaStatus, maxTravelDistance);
        
        Carer savedCarer = carerRepository.saveAndFlush(carer);
        
        // Emit NewCarer event
        NewCarer event = new NewCarer(
            savedCarer.getId(), firstName, lastName, email, phone, location,
            grade, qualifications, visaStatus, maxTravelDistance
        );
        
        kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);
        
        return savedCarer;
    }

    public Carer updateCarer(UUID carerId, CarerUpdates updates, String updateReason) {
        if (updates == null) {
            throw new DomainValidationException("updates must not be null");
        }
        Carer carer = carerRepository.findByIdForUpdate(carerId)
            .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));
        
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
            Carer savedCarer = carerRepository.saveAndFlush(carer);
            
            // Emit CarerUpdated event
            CarerUpdated event = new CarerUpdated(
                    carerId, changedFields, updateReason != null ? updateReason : "");
            kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);
            
            return savedCarer;
        }
        
        return carer;
    }

    public Carer updateCarerStatus(UUID carerId, Carer.CarerStatus newStatus, String reason) {
        if (newStatus == null) {
            throw new DomainValidationException("status is required");
        }
        CarerUpdates updates = new CarerUpdates();
        updates.setStatus(newStatus);
        return updateCarer(carerId, updates, reason);
    }

    @Transactional(readOnly = true)
    public Carer getCarer(UUID carerId) {
        return carerRepository.findById(carerId)
            .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));
    }

    @Transactional(readOnly = true)
    public PageResponse<CarerResponse> getCarers(int page, int size) {
        PageResponse.validatePagination(page, size);
        Page<Carer> result = carerRepository.findAll(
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
    public void blockAvailability(UUID carerId, LocalDateTime startTime, LocalDateTime endTime, 
                                  UUID bookingId, String blockedBy) {
        blockAvailability(carerId, startTime, endTime, bookingId, blockedBy, null);
    }

    public void blockAvailability(UUID carerId, LocalDateTime startTime, LocalDateTime endTime, 
                                  UUID bookingId, String blockedBy, String rawIdempotencyKey) {
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new DomainValidationException("endTime must be after startTime");
        }
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);

        // Lock carer row first to serialize concurrent retries with the same key and overlap checks
        Carer carer = carerRepository.findByIdForUpdate(carerId)
            .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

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

        // Create new block
        CarerAvailabilityBlock block = new CarerAvailabilityBlock(
            carerId, bookingId, startTime, endTime, blockedBy);
        
        availabilityBlockRepository.saveAndFlush(block);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new CarerIdempotencyRecord(idempotencyKey, OPERATION_BLOCK, carerId, bookingId, fingerprint));
        }
    }

    public void unblockAvailability(UUID carerId, UUID bookingId, String unblockedBy) {
        unblockAvailability(carerId, bookingId, unblockedBy, null);
    }

    public void unblockAvailability(UUID carerId, UUID bookingId, String unblockedBy, String rawIdempotencyKey) {
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);

        // Verify carer exists (unblocking remains permitted for INACTIVE/SUSPENDED carers on pullout/cancellation)
        carerRepository.findByIdForUpdate(carerId)
            .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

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
    public List<CarerAvailabilityBlock> getCarerAvailabilityBlocks(UUID carerId) {
        return availabilityBlockRepository.findByCarerId(carerId);
    }

    private static void validateMaxTravelDistance(Integer maxTravelDistance) {
        if (maxTravelDistance != null && maxTravelDistance < 0) {
            throw new DomainValidationException("maxTravelDistance must be non-negative");
        }
    }

    private static Map<String, Object> changeEntry(Object oldValue, Object newValue) {
        Map<String, Object> entry = new HashMap<>();
        entry.put("old", oldValue);
        entry.put("new", newValue);
        return entry;
    }
}
