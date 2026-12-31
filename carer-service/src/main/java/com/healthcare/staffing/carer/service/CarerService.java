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
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.GeoCoordinates;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Transactional(timeout = 4)
public class CarerService {

    private final CarerRepository carerRepository;
    private final CarerAvailabilityBlockRepository availabilityBlockRepository;
    private final CarerIdempotencyRecordRepository idempotencyRecordRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final int maxTravelDistanceLimit;

    public static final int DEFAULT_MAX_TRAVEL_DISTANCE_LIMIT = 50;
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
        return createCarer(
                principal, requestedOrganisationId, firstName, lastName, email, phone,
                location, null, null, grade, qualifications, visaStatus, maxTravelDistance);
    }

    public Carer createCarer(
            SanitasPrincipal principal,
            UUID requestedOrganisationId,
            String firstName,
            String lastName,
            String email,
            String phone,
            String location,
            Double latitude,
            Double longitude,
            String grade,
            List<String> qualifications,
            String visaStatus,
            Integer maxTravelDistance) {
        Objects.requireNonNull(principal, "principal must not be null");
        UUID organisationId = principal.resolveOrganisationIdForWrite(requestedOrganisationId);
        principal.requireCanManageOrganisation(organisationId);
        String actor = principal.auditActor();

        validateMaxTravelDistance(maxTravelDistance);
        GeoCoordinates.validateOptionalPair(latitude, longitude);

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
        carer.setLatitude(latitude);
        carer.setLongitude(longitude);

        Carer savedCarer = carerRepository.saveAndFlush(carer);

        // Emit v1 PII-minimised NewCarer event: excludes email, phone, and raw visaStatus, and
        // coarsens home coordinates to 2 decimal places (~0.5mi) while keeping exact coordinates in carer_db
        NewCarer event = new NewCarer(
                savedCarer.getId(),
                organisationId,
                firstName,
                lastName,
                location,
                GeoCoordinates.roundCoarse(latitude),
                GeoCoordinates.roundCoarse(longitude),
                grade,
                qualifications,
                WorkAuthorization.fromVisaStatus(visaStatus),
                maxTravelDistance,
                savedCarer.getStatus().name(),
                versionOf(savedCarer),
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

        boolean dbChanged = false;
        CarerChanges eventChanges = new CarerChanges();

        if (updates.getFirstName() != null && !updates.getFirstName().equals(carer.getFirstName())) {
            eventChanges.setFirstName(updates.getFirstName());
            carer.setFirstName(updates.getFirstName());
            dbChanged = true;
        }

        if (updates.getLastName() != null && !updates.getLastName().equals(carer.getLastName())) {
            eventChanges.setLastName(updates.getLastName());
            carer.setLastName(updates.getLastName());
            dbChanged = true;
        }

        // Direct contact PII stays strictly inside carer_db; never replicated onto Kafka events
        if (updates.getEmail() != null && !updates.getEmail().equals(carer.getEmail())) {
            carer.setEmail(updates.getEmail());
            dbChanged = true;
        }

        if (updates.getPhone() != null && !updates.getPhone().equals(carer.getPhone())) {
            carer.setPhone(updates.getPhone());
            dbChanged = true;
        }

        // Require latitude and longitude together on updates; never mix a single new coordinate with a stale partner
        GeoCoordinates.validateOptionalPair(updates.getLatitude(), updates.getLongitude());

        boolean locationChanged = updates.getLocation() != null && !updates.getLocation().equals(carer.getLocation());
        boolean hasExistingCoordinates = carer.getLatitude() != null || carer.getLongitude() != null;
        if (locationChanged && hasExistingCoordinates && updates.getLatitude() == null) {
            throw new DomainValidationException(
                    "latitude and longitude must be provided when changing location on a carer with coordinates");
        }

        if (locationChanged) {
            eventChanges.setLocation(updates.getLocation());
            carer.setLocation(updates.getLocation());
            dbChanged = true;
        }

        if (updates.getLatitude() != null) {
            Double oldCoarseLat = GeoCoordinates.roundCoarse(carer.getLatitude());
            Double oldCoarseLon = GeoCoordinates.roundCoarse(carer.getLongitude());
            Double newCoarseLat = GeoCoordinates.roundCoarse(updates.getLatitude());
            Double newCoarseLon = GeoCoordinates.roundCoarse(updates.getLongitude());
            if (!Objects.equals(updates.getLatitude(), carer.getLatitude())) {
                carer.setLatitude(updates.getLatitude());
                dbChanged = true;
            }
            if (!Objects.equals(updates.getLongitude(), carer.getLongitude())) {
                carer.setLongitude(updates.getLongitude());
                dbChanged = true;
            }
            if (!Objects.equals(newCoarseLat, oldCoarseLat)) {
                eventChanges.setLatitude(newCoarseLat);
            }
            if (!Objects.equals(newCoarseLon, oldCoarseLon)) {
                eventChanges.setLongitude(newCoarseLon);
            }
        }

        if (updates.getGrade() != null && !updates.getGrade().equals(carer.getGrade())) {
            eventChanges.setGrade(updates.getGrade());
            carer.setGrade(updates.getGrade());
            dbChanged = true;
        }

        if (updates.getQualifications() != null
                && !Objects.equals(updates.getQualifications(), carer.getQualifications())) {
            List<String> newQualifications = List.copyOf(updates.getQualifications());
            eventChanges.setQualifications(newQualifications);
            carer.setQualifications(new ArrayList<>(newQualifications));
            dbChanged = true;
        }

        // Raw visaStatus stays inside carer_db; Kafka carries only derived WorkAuthorization when tier changes
        if (updates.getVisaStatus() != null && !updates.getVisaStatus().equals(carer.getVisaStatus())) {
            WorkAuthorization oldAuth = WorkAuthorization.fromVisaStatus(carer.getVisaStatus());
            WorkAuthorization newAuth = WorkAuthorization.fromVisaStatus(updates.getVisaStatus());
            carer.setVisaStatus(updates.getVisaStatus());
            dbChanged = true;
            if (oldAuth != newAuth) {
                eventChanges.setWorkAuthorization(newAuth);
            }
        }

        if (updates.getMaxTravelDistance() != null) {
            validateMaxTravelDistance(updates.getMaxTravelDistance());
            if (!Objects.equals(updates.getMaxTravelDistance(), carer.getMaxTravelDistance())) {
                eventChanges.setMaxTravelDistance(updates.getMaxTravelDistance());
                carer.setMaxTravelDistance(updates.getMaxTravelDistance());
                dbChanged = true;
            }
        }

        if (updates.getStatus() != null && updates.getStatus() != carer.getStatus()) {
            eventChanges.setStatus(updates.getStatus().name());
            carer.setStatus(updates.getStatus());
            dbChanged = true;
        }

        if (dbChanged) {
            carer.setUpdatedBy(actor);
            Carer savedCarer = carerRepository.saveAndFlush(carer);

            if (!eventChanges.isEmpty()) {
                // Emit v1 PII-minimised CarerUpdated event with typed changes, aggregate version, and actor
                CarerUpdated event = new CarerUpdated(
                        carerId,
                        eventChanges,
                        updateReason != null ? updateReason : "",
                        versionOf(savedCarer),
                        actor);
                kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);
            }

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

    /**
     * Erases a carer record and past availability blocks (ORG_ADMIN only, org-scoped)
     * and publishes a v1 {@link CarerDeleted} event with a strictly monotonic {@code aggregateVersion}
     * ({@code version + 1}), awaiting broker confirmation within the transaction budget so a publish
     * failure rolls back the DB delete cleanly rather than leaving stale Redis projections behind
     * (PF-35 / #61, RM-15 / #53). Rejects deletion with HTTP 409 Conflict if the carer still holds
     * any active or upcoming availability blocks ({@code endTime > now}).
     */
    public void deleteCarer(SanitasPrincipal principal, UUID carerId) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (!principal.isOrgAdmin()) {
            throw new DomainForbiddenException("Only organisation admins can delete carer records");
        }
        String actor = principal.auditActor();
        principal.requireOrgId();

        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));
        principal.requireCanManageOrganisation(carer.getOrganisationId());

        if (availabilityBlockRepository.existsByCarerIdAndEndTimeAfter(carerId, Instant.now())) {
            throw new DomainConflictException(
                    "Carer has active or upcoming availability blocks and cannot be deleted until unassigned");
        }

        UUID organisationId = carer.getOrganisationId();
        long deletionVersion = versionOf(carer) + 1L;

        availabilityBlockRepository.deleteByCarerId(carerId);
        availabilityBlockRepository.flush();
        carerRepository.delete(carer);
        carerRepository.flush();

        CarerDeleted event = new CarerDeleted(carerId, organisationId, deletionVersion, actor);
        try {
            var sendFuture = kafkaTemplate.send(CARER_EVENTS_TOPIC, event.getCarerId().toString(), event);
            if (sendFuture == null) {
                throw new IllegalStateException("KafkaTemplate returned null future for CarerDeleted publish");
            }
            sendFuture.get(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DownstreamServiceException(
                    "Interrupted while publishing carer deletion event; erasure aborted",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        } catch (Exception e) {
            throw new DownstreamServiceException(
                    "Failed to publish carer deletion event; erasure aborted",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    e);
        }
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
            Instant startTime,
            Instant endTime,
            UUID bookingId) {
        blockAvailability(principal, carerId, startTime, endTime, bookingId, null);
    }

    public void blockAvailability(
            SanitasPrincipal principal,
            UUID carerId,
            Instant startTime,
            Instant endTime,
            UUID bookingId,
            String rawIdempotencyKey) {
        blockAvailability(principal, carerId, startTime, endTime, bookingId, rawIdempotencyKey, null);
    }

    /**
     * Blocks a carer's time for a booking.
     *
     * @param rawBlockToken identifies the reservation that owns this block, so that only a release
     *                      carrying the same token (or none) can remove it; may be {@code null}
     */
    public void blockAvailability(
            SanitasPrincipal principal,
            UUID carerId,
            Instant startTime,
            Instant endTime,
            UUID bookingId,
            String rawIdempotencyKey,
            String rawBlockToken) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new DomainValidationException("endTime must be after startTime");
        }
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String blockToken = IdempotencyKeys.normalizeOptionalAssignmentToken(rawBlockToken);
        String actor = principal.auditActor();

        // Fail fast before DB lock if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        // Lock carer row first to serialize concurrent retries with the same key and overlap checks
        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());

        // The token is hashed, because its full length doesn't fit in the stored fingerprint. Without a
        // token the fingerprint keeps its earlier form, so stored keys still match
        String fingerprint = OPERATION_BLOCK + ":" + carerId + ":" + bookingId + ":" + startTime + ":" + endTime
                + (blockToken != null ? ":" + sha256Hex(blockToken) : "");
        // Also match the pre-#29 LocalDateTime text form (e.g. 2027-05-01T08:00) so replaying an in-flight
        // assignment key across the UTC Instant upgrade stays idempotent instead of returning 409
        String legacyUtcFingerprint = OPERATION_BLOCK + ":" + carerId + ":" + bookingId + ":"
                + LocalDateTime.ofInstant(startTime, ZoneOffset.UTC) + ":"
                + LocalDateTime.ofInstant(endTime, ZoneOffset.UTC);
        if (idempotencyKey != null) {
            Optional<CarerIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (existing.get().matches(OPERATION_BLOCK, carerId, bookingId, fingerprint)
                        || existing.get().matches(OPERATION_BLOCK, carerId, bookingId, legacyUtcFingerprint)) {
                    if (blockToken != null) {
                        requireBlockStillHeld(carerId, bookingId, blockToken);
                    }
                    return;
                }
                throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
            }
        }

        if (!carer.isActive()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                    "Carer is not active and cannot be assigned (current status: " + carer.getStatus() + ")");
        }

        // Check for overlapping blocks
        List<CarerAvailabilityBlock> overlapping = availabilityBlockRepository
                .findOverlappingBlocks(carerId, startTime, endTime);

        if (!overlapping.isEmpty()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                    "Carer has overlapping availability blocks during this time");
        }

        // Create new block with unspoofable authenticated actor
        CarerAvailabilityBlock block = new CarerAvailabilityBlock(
                carerId, bookingId, startTime, endTime, actor, blockToken);

        availabilityBlockRepository.saveAndFlush(block);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new CarerIdempotencyRecord(idempotencyKey, OPERATION_BLOCK, carerId, bookingId, fingerprint));
        }
    }

    private static String sha256Hex(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * A replayed block call must not report success once its block was released: the caller would
     * book a carer whose time is no longer reserved.
     */
    private void requireBlockStillHeld(UUID carerId, UUID bookingId, String blockToken) {
        boolean held = availabilityBlockRepository.findByCarerIdAndBookingId(carerId, bookingId)
                .filter(block -> blockToken.equals(block.getBlockToken()))
                .isPresent();
        if (!held) {
            throw new DomainConflictException("The availability block of this request is no longer held");
        }
    }

    public void unblockAvailability(SanitasPrincipal principal, UUID carerId, UUID bookingId) {
        unblockAvailability(principal, carerId, bookingId, null);
    }

    public void unblockAvailability(
            SanitasPrincipal principal, UUID carerId, UUID bookingId, String rawIdempotencyKey) {
        unblockAvailability(principal, carerId, bookingId, rawIdempotencyKey, null);
    }

    /**
     * Releases a carer's time for a booking.
     *
     * @param rawExpectedBlockToken when set, only a block created with this token is released and any
     *                              other block is reported as not found; {@code null} releases the
     *                              block whatever its token
     */
    public void unblockAvailability(
            SanitasPrincipal principal,
            UUID carerId,
            UUID bookingId,
            String rawIdempotencyKey,
            String rawExpectedBlockToken) {
        Objects.requireNonNull(principal, "principal must not be null");
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String expectedToken = IdempotencyKeys.normalizeOptionalAssignmentToken(rawExpectedBlockToken);
        principal.auditActor();

        // Fail fast before DB lock if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        // Verify carer exists (unblocking remains permitted for INACTIVE/SUSPENDED carers on pullout/cancellation)
        Carer carer = carerRepository.findByIdForUpdate(carerId)
                .orElseThrow(() -> new ResourceNotFoundException("Carer not found: " + carerId));

        principal.requireCanAccessCarerRecord(carerId, carer.getOrganisationId());

        // Without a token the fingerprint keeps its earlier form, so stored keys still match
        String fingerprint = OPERATION_UNBLOCK + ":" + carerId + ":" + bookingId
                + (expectedToken != null ? ":" + expectedToken : "");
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
                .findByCarerIdAndBookingId(carerId, bookingId)
                .filter(block -> expectedToken == null || expectedToken.equals(block.getBlockToken()));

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

    /**
     * Releases every block held for a booking, for system callers that know the booking has ended but
     * not who was assigned. Releasing nothing is success, so callers can retry.
     */
    public List<UUID> releaseBookingBlocks(SanitasPrincipal principal, UUID bookingId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(bookingId, "bookingId must not be null");
        if (!principal.isSystemReconciler()) {
            throw new DomainForbiddenException("Only system reconciliation may release blocks by booking");
        }
        List<UUID> released = new ArrayList<>();
        for (CarerAvailabilityBlock block : availabilityBlockRepository.findByBookingId(bookingId)) {
            // Same per-carer lock as block and unblock
            carerRepository.findByIdForUpdate(block.getCarerId());
            availabilityBlockRepository.delete(block);
            released.add(block.getCarerId());
        }
        availabilityBlockRepository.flush();
        return released;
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

    private static long versionOf(Carer carer) {
        return carer.getVersion() != null ? carer.getVersion() : 0L;
    }
}
