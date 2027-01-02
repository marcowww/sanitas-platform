package com.healthcare.staffing.invitation.service;

import com.healthcare.staffing.invitation.client.BookingLockClient;
import com.healthcare.staffing.invitation.client.BookingLookupClient;
import com.healthcare.staffing.invitation.client.CarerLookupClient;
import com.healthcare.staffing.invitation.client.OrchestrationClient;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.invitation.dto.BookingSummary;
import com.healthcare.staffing.invitation.dto.CarerSummary;
import com.healthcare.staffing.invitation.dto.InvitationDecision;
import com.healthcare.staffing.invitation.dto.InvitationResponse;
import com.healthcare.staffing.invitation.repository.InvitationIdempotencyRecordRepository;
import com.healthcare.staffing.invitation.repository.InvitationRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateCarer;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateShift;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CarerScheduleSummary;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.EligibilityEvaluation;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ExclusionReason;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ScheduledInterval;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.ShiftTermsPolicy;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.events.invitation.InvitationAccepted;
import com.healthcare.staffing.shared.events.invitation.InvitationCreated;
import com.healthcare.staffing.shared.events.invitation.InvitationDeclined;
import com.healthcare.staffing.shared.events.invitation.InvitationExpired;
import com.healthcare.staffing.shared.events.invitation.InvitationSupersedeReason;
import com.healthcare.staffing.shared.events.invitation.InvitationSuperseded;
import com.healthcare.staffing.shared.events.invitation.InvitationWithdrawalReason;
import com.healthcare.staffing.shared.events.invitation.InvitationWithdrawn;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.persistence.OptimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class InvitationService {

    public static final String INVITATION_EVENTS_TOPIC = "invitation-events";
    public static final int DEFAULT_MAX_PENDING_PER_SHIFT = 20;
    public static final int DEFAULT_EXPIRY_HOURS = 24;
    public static final long DEFAULT_PREPARING_TIMEOUT_SECONDS = 60L;
    public static final int DEFAULT_LOCK_MAINTENANCE_BATCH_SIZE = 50;
    public static final String SYSTEM_ACTOR = "SYSTEM:invitation-service";
    public static final String REASON_BOOKING_CANCELLED = "Booking cancelled";
    public static final String REASON_SHIFT_TERMS_MODIFIED = "Shift terms modified";

    private static final Duration MIN_EXPIRY_LEAD = Duration.ofMinutes(15);
    private static final Duration MAX_EXPIRY_WINDOW = Duration.ofDays(7);
    private static final int MAX_PAGE_SIZE = 100;
    private static final String OPERATION_CREATE = "CREATE";
    private static final String OPERATION_RESPOND = "RESPOND";
    private static final String OPERATION_WITHDRAW = "WITHDRAW";
    private static final String IDEMPOTENCY_CONFLICT_MESSAGE =
            "Idempotency-Key was already used with different request parameters";
    private static final Sort DEFAULT_LIST_SORT = Sort.by(
            Sort.Order.desc("createdAt"),
            Sort.Order.asc("id"));

    private static final Logger logger = LoggerFactory.getLogger(InvitationService.class);

    private final InvitationRepository invitationRepository;
    private final InvitationIdempotencyRecordRepository idempotencyRecordRepository;
    private final BookingLookupClient bookingLookupClient;
    private final BookingLockClient bookingLockClient;
    private final CarerLookupClient carerLookupClient;
    private final OrchestrationClient orchestrationClient;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final TransactionOperations transactionOperations;
    private final HardEligibilityEvaluator eligibilityEvaluator;
    private final Clock clock;
    private final int maxPendingPerShift;
    private final int defaultExpiryHours;
    private final Duration preparingTimeout;
    private final int lockMaintenanceBatchSize;

    @Autowired
    public InvitationService(
            InvitationRepository invitationRepository,
            InvitationIdempotencyRecordRepository idempotencyRecordRepository,
            BookingLookupClient bookingLookupClient,
            BookingLockClient bookingLockClient,
            CarerLookupClient carerLookupClient,
            OrchestrationClient orchestrationClient,
            KafkaTemplate<String, Object> kafkaTemplate,
            TransactionOperations transactionOperations,
            Clock clock,
            @Value("${sanitas.matching.platform-catchment-radius-miles:"
                    + HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES + "}")
            int platformCatchmentRadiusMiles,
            @Value("${sanitas.invitations.max-pending-per-shift:" + DEFAULT_MAX_PENDING_PER_SHIFT + "}")
            int maxPendingPerShift,
            @Value("${sanitas.invitations.default-expiry-hours:" + DEFAULT_EXPIRY_HOURS + "}")
            int defaultExpiryHours,
            @Value("${sanitas.invitations.preparing-timeout-seconds:" + DEFAULT_PREPARING_TIMEOUT_SECONDS + "}")
            long preparingTimeoutSeconds,
            @Value("${sanitas.invitations.lock-maintenance-batch-size:" + DEFAULT_LOCK_MAINTENANCE_BATCH_SIZE + "}")
            int lockMaintenanceBatchSize) {
        if (maxPendingPerShift <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.max-pending-per-shift must be positive");
        }
        if (defaultExpiryHours <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.default-expiry-hours must be positive");
        }
        if (preparingTimeoutSeconds <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.preparing-timeout-seconds must be positive");
        }
        if (lockMaintenanceBatchSize <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.lock-maintenance-batch-size must be positive");
        }
        this.invitationRepository = invitationRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.bookingLookupClient = bookingLookupClient;
        this.bookingLockClient = bookingLockClient;
        this.carerLookupClient = carerLookupClient;
        this.orchestrationClient = orchestrationClient;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionOperations = transactionOperations != null
                ? transactionOperations
                : TransactionOperations.withoutTransaction();
        this.clock = clock;
        this.eligibilityEvaluator = new HardEligibilityEvaluator(platformCatchmentRadiusMiles);
        this.maxPendingPerShift = maxPendingPerShift;
        this.defaultExpiryHours = defaultExpiryHours;
        this.preparingTimeout = Duration.ofSeconds(preparingTimeoutSeconds);
        this.lockMaintenanceBatchSize = lockMaintenanceBatchSize;
    }

    /**
     * Convenience constructor for pure unit tests without a Spring {@link TransactionOperations} bean.
     */
    InvitationService(
            InvitationRepository invitationRepository,
            InvitationIdempotencyRecordRepository idempotencyRecordRepository,
            BookingLookupClient bookingLookupClient,
            BookingLockClient bookingLockClient,
            CarerLookupClient carerLookupClient,
            OrchestrationClient orchestrationClient,
            KafkaTemplate<String, Object> kafkaTemplate,
            Clock clock,
            int platformCatchmentRadiusMiles,
            int maxPendingPerShift,
            int defaultExpiryHours) {
        this(
                invitationRepository,
                idempotencyRecordRepository,
                bookingLookupClient,
                bookingLockClient,
                carerLookupClient,
                orchestrationClient,
                kafkaTemplate,
                TransactionOperations.withoutTransaction(),
                clock,
                platformCatchmentRadiusMiles,
                maxPendingPerShift,
                defaultExpiryHours,
                DEFAULT_PREPARING_TIMEOUT_SECONDS,
                DEFAULT_LOCK_MAINTENANCE_BATCH_SIZE);
    }

    /**
     * Creates a targeted or standard shift invitation using a 3-step lock protocol (#37, #38, #43, #80):
     * <ol>
     *   <li>Authoritative preflight outside any DB transaction, then Tx 1 inserts a hidden
     *       {@code PREPARING} row (counted toward spam caps) and idempotency record.</li>
     *   <li>Outside any DB transaction, acquires the shift's invitation lock in {@code booking-service}
     *       (optionally declining waiting carer requests when {@code declineWaiting} is true).</li>
     *   <li>Tx 2 promotes {@code PREPARING -> PENDING} and marks {@code lockSynced = true}, then emits
     *       {@code InvitationCreated}.</li>
     * </ol>
     *
     * <p>Note: DB persistence and Kafka publication are not yet atomic (transactional outbox #1
     * is tracked in Milestone #22); {@code saveAndFlush} runs before {@code kafkaTemplate.send}.
     */
    public Invitation createInvitation(
            SanitasPrincipal principal,
            UUID bookingId,
            UUID carerId,
            String rawMessage,
            Instant requestedExpiresAt,
            String rawIdempotencyKey) {
        return createInvitation(
                principal, bookingId, carerId, rawMessage, requestedExpiresAt, false, rawIdempotencyKey);
    }

    public Invitation createInvitation(
            SanitasPrincipal principal,
            UUID bookingId,
            UUID carerId,
            String rawMessage,
            Instant requestedExpiresAt,
            boolean declineWaiting,
            String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        String actor = principal.auditActor();
        UUID callerOrgId = principal.requireOrgId();
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only organisation administrators or facility managers may create invitations");
        }
        if (principal.isFacilityManager() && !principal.isOrgAdmin()) {
            principal.requireFacilityIds();
        }

        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String normalizedMessage = normalizeOptionalText(rawMessage);
        String fingerprint = buildCreateFingerprint(
                callerOrgId, bookingId, carerId, normalizedMessage, requestedExpiresAt, declineWaiting);

        Invitation preparing = null;
        boolean resumed = false;

        // Fast-path idempotency check before preflight HTTP calls
        if (idempotencyKey != null) {
            CreateIdempotencyHit hit = transactionOperations.execute(
                    status -> lookupCreateIdempotency(principal, idempotencyKey, fingerprint));
            if (hit != null) {
                if (hit.replayed() != null) {
                    return hit.replayed();
                }
                preparing = hit.preparingToResume();
                resumed = true;
            }
        }

        if (!resumed) {
            // Capture creation timestamp BEFORE loading the booking so any prior booking event
            // has occurredAt < createdAt and will not cancel/supersede this invitation on replay (Finding 3).
            Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);

            // Load authoritative state from owning write services (outside any DB transaction)
            BookingSummary booking = bookingLookupClient.getBooking(bookingId);
            principal.requireCanManageFacility(booking.organisationId(), booking.facilityId());

            CarerSummary carer = carerLookupClient.getCarer(carerId);
            List<AvailabilityBlockSummary> blocks = carerLookupClient.getAvailabilityBlocks(carerId);

            if (!"OPEN".equals(booking.status()) && !"HELD".equals(booking.status())) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.SHIFT_NOT_OPEN,
                        "Shift is not open for invitations");
            }

            Instant minStartThreshold = now.plus(MIN_EXPIRY_LEAD);
            if (!booking.startTime().isAfter(minStartThreshold)) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.SHIFT_ALREADY_STARTED,
                        "Cannot send an invitation within 15 minutes of shift start or after the shift has started");
            }

            Instant resolvedExpiresAt = resolveAndValidateExpiresAt(now, booking.startTime(), requestedExpiresAt)
                    .truncatedTo(ChronoUnit.MICROS);

            // Authoritative D-17 hard eligibility + hard availability evaluation; soft preferences allowed (PF-53).
            // HELD shifts are checked against eligibility rules and then decided by booking-service's lock gate.
            EligibilityEvaluation evaluation = evaluateEligibility(carer, blocks, booking);
            if (!evaluation.hardEligible()) {
                if (evaluation.hardEligibilityReasons().contains(ExclusionReason.SHIFT_NOT_OPEN)) {
                    throw DomainConflictException.withReasonCode(
                            ConflictReasonCodes.SHIFT_NOT_OPEN,
                            "Shift is not open for invitations");
                }
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                        "Carer does not satisfy hard eligibility requirements for this shift");
            }
            if (!evaluation.hardAvailable()) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                        "Carer has an overlapping committed booking during this shift");
            }

            List<String> softReasons = evaluation.softExclusionReasons().stream()
                    .map(Enum::name)
                    .toList();

            // Tx 1: re-check idempotency, expire overdue rows inline, check spam caps (PREPARING + PENDING),
            // and insert hidden PREPARING row + idempotency record.
            CreatePreparation prep = transactionOperations.execute(status -> {
                if (idempotencyKey != null) {
                    CreateIdempotencyHit hit = lookupCreateIdempotency(principal, idempotencyKey, fingerprint);
                    if (hit != null) {
                        if (hit.replayed() != null) {
                            return CreatePreparation.replayed(hit.replayed());
                        }
                        return CreatePreparation.resume(hit.preparingToResume());
                    }
                }

                List<Invitation> expired = expireOverdueInvitations(bookingId, now);

                if (invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(
                        bookingId, carerId, InvitationStatus.ACTIVE_STATUSES)) {
                    throw DomainConflictException.withReasonCode(
                            ConflictReasonCodes.DUPLICATE_PENDING_INVITATION,
                            "A pending invitation already exists for this carer and shift");
                }
                if (invitationRepository.countByBookingIdAndStatusIn(
                        bookingId, InvitationStatus.ACTIVE_STATUSES) >= maxPendingPerShift) {
                    throw DomainConflictException.withReasonCode(
                            ConflictReasonCodes.SHIFT_INVITATION_LIMIT_REACHED,
                            "Maximum number of pending invitations reached for this shift");
                }

                Invitation draft = Invitation.preparing(
                        UUID.randomUUID(),
                        booking.organisationId(),
                        booking.facilityId(),
                        bookingId,
                        carerId,
                        booking.hourlyRate(),
                        booking.effectiveTermsVersion(),
                        normalizedMessage,
                        softReasons,
                        resolvedExpiresAt,
                        actor,
                        now);
                draft.recordShiftSnapshot(booking.startTime(), booking.endTime(), booking.location());

                Invitation saved = invitationRepository.saveAndFlush(draft);

                if (idempotencyKey != null) {
                    idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                            idempotencyKey, OPERATION_CREATE, saved.getId(), fingerprint, now));
                }
                return CreatePreparation.created(saved, expired);
            });

            // Overdue expirations committed in Tx 1: emit events and release their locks immediately
            for (Invitation overdue : prep.expired()) {
                publishExpired(overdue, now);
                releaseLockBestEffort(overdue);
            }

            if (prep.replayed() != null) {
                return prep.replayed();
            }
            preparing = prep.preparing();
            resumed = prep.resumed();
        }

        // Step 2: Acquire shift invitation lock on booking-service (outside any DB transaction)
        try {
            bookingLockClient.acquireLock(
                    preparing.getId(),
                    preparing.getBookingId(),
                    preparing.getCarerId(),
                    preparing.getExpiresAt(),
                    preparing.effectiveShiftTermsVersion(),
                    declineWaiting);
        } catch (DownstreamServiceException ex) {
            cleanupFailedPreparingInvitation(preparing, resumed, ex);
            throw ex;
        }

        // Step 3 (Tx 2): Promote PREPARING -> PENDING, mark lockSynced = true, then emit InvitationCreated
        Instant promotedAt = Instant.now(clock);
        PromoteResult promoted = promotePreparingToPending(preparing, actor, promotedAt);
        if (promoted.aborted()) {
            releaseLockBestEffort(preparing);
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.INVITATION_NOT_PENDING,
                    "Invitation preparation timed out and was cancelled; please try again");
        }
        if (promoted.alreadyPromoted()) {
            return promoted.invitation();
        }

        Invitation saved = promoted.invitation();
        InvitationCreated event = new InvitationCreated(
                saved.getId(),
                saved.getBookingId(),
                saved.getCarerId(),
                saved.getOrganisationId(),
                saved.getFacilityId(),
                saved.getExpiresAt(),
                saved.getSoftExclusionReasons(),
                saved.aggregateVersion(),
                actor);
        kafkaTemplate.send(INVITATION_EVENTS_TOPIC, saved.getId().toString(), event);
        logger.info("Created invitationId={} for bookingId={}", saved.getId(), saved.getBookingId());
        return saved;
    }

    private CreateIdempotencyHit lookupCreateIdempotency(
            SanitasPrincipal principal, String idempotencyKey, String fingerprint) {
        Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
        if (existing.isEmpty()) {
            return null;
        }
        if (!existing.get().matches(OPERATION_CREATE, fingerprint)) {
            throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
        }
        Invitation existingInvitation = invitationRepository.findById(existing.get().getInvitationId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Invitation not found: " + existing.get().getInvitationId()));
        requireCanViewInvitation(principal, existingInvitation);
        if (existingInvitation.getStatus() == InvitationStatus.PREPARING) {
            return CreateIdempotencyHit.resume(existingInvitation);
        }
        if (!existingInvitation.getStatus().isVisible()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.INVITATION_NOT_PENDING,
                    "Previous invitation attempt was cancelled; please retry with a new Idempotency-Key");
        }
        return CreateIdempotencyHit.replayed(existingInvitation);
    }

    private void cleanupFailedPreparingInvitation(
            Invitation preparing, boolean resumed, DownstreamServiceException ex) {
        boolean isTryAgainShortly = ConflictReasonCodes.TRY_AGAIN_SHORTLY.equals(ex.getReasonCode());
        if (isTryAgainShortly) {
            if (!resumed) {
                // First attempt wrote nothing in booking-service; clean up PREPARING + key so manager can retry.
                deletePreparingRowAndIdempotencyKey(preparing.getId());
            }
            // On a resumed attempt, an earlier uncertain attempt may already hold the lock: keep PREPARING + key.
            return;
        }

        if (ex.isUnknownOutcome()) {
            return;
        }

        boolean isClientRefusal = ex.getStatusCode() >= 400 && ex.getStatusCode() < 500;
        if (resumed && !isClientRefusal) {
            // An earlier attempt may have acquired a lock while token-provider/network failed before this retry;
            // keep PREPARING intact for a subsequent retry or scheduled cleanup.
            return;
        }

        if (!resumed) {
            // First attempt received a definite refusal or pre-dispatch failure: no lock could have been created.
            deletePreparingRowAndIdempotencyKey(preparing.getId());
            return;
        }

        // Resumed attempt got a definite 4xx refusal: an earlier uncertain attempt may have left an active lock
        // in booking-service unless booking-service already reported INVITATION_NOT_PENDING (release tombstone).
        boolean needsRelease = !ConflictReasonCodes.INVITATION_NOT_PENDING.equals(ex.getReasonCode());
        if (!needsRelease) {
            deletePreparingRowAndIdempotencyKey(preparing.getId());
            return;
        }

        Instant now = Instant.now(clock);
        Invitation aborted = null;
        try {
            aborted = transactionOperations.execute(status -> {
                Invitation current = invitationRepository.findById(preparing.getId()).orElse(null);
                if (current == null || current.getStatus() != InvitationStatus.PREPARING) {
                    return null;
                }
                idempotencyRecordRepository.deleteByInvitationId(current.getId());
                current.setStatus(InvitationStatus.ABORTED);
                current.setLockReleasePending(true);
                current.setUpdatedAt(now);
                current.setUpdatedBy(SYSTEM_ACTOR);
                return invitationRepository.saveAndFlush(current);
            });
        } catch (RuntimeException cleanupEx) {
            logger.warn("Abort of resumed PREPARING invitationId={} failed (scheduler will clean up); exception type: {}",
                    preparing.getId(), cleanupEx.getClass().getSimpleName());
        }
        if (aborted != null && aborted.isLockReleasePending()) {
            releaseLockBestEffort(aborted);
        }
    }

    private void deletePreparingRowAndIdempotencyKey(UUID invitationId) {
        try {
            transactionOperations.execute(status -> {
                Invitation current = invitationRepository.findById(invitationId).orElse(null);
                if (current != null && current.getStatus() == InvitationStatus.PREPARING) {
                    idempotencyRecordRepository.deleteByInvitationId(current.getId());
                    invitationRepository.delete(current);
                    invitationRepository.flush();
                }
                return null;
            });
        } catch (RuntimeException cleanupEx) {
            logger.warn("Immediate cleanup of refused PREPARING invitationId={} failed (scheduler will clean up); exception type: {}",
                    invitationId, cleanupEx.getClass().getSimpleName());
        }
    }

    private PromoteResult promotePreparingToPending(Invitation preparing, String actor, Instant promotedAt) {
        try {
            return transactionOperations.execute(status -> {
                Invitation current = invitationRepository.findById(preparing.getId()).orElse(null);
                if (current == null || current.getStatus() == InvitationStatus.ABORTED) {
                    return PromoteResult.abortedResult();
                }
                if (current.getStatus().isVisible()) {
                    return PromoteResult.alreadyPromotedResult(current);
                }
                current.setStatus(InvitationStatus.PENDING);
                current.setLockSynced(true);
                current.setUpdatedAt(promotedAt);
                current.setUpdatedBy(actor);
                return PromoteResult.promotedResult(invitationRepository.saveAndFlush(current));
            });
        } catch (OptimisticLockingFailureException | OptimisticLockException e) {
            Invitation reloaded = transactionOperations.execute(
                    status -> invitationRepository.findById(preparing.getId()).orElse(null));
            if (reloaded == null || reloaded.getStatus() == InvitationStatus.ABORTED) {
                return PromoteResult.abortedResult();
            }
            if (reloaded.getStatus().isVisible()) {
                return PromoteResult.alreadyPromotedResult(reloaded);
            }
            throw new DownstreamServiceException(
                    "Invitation lock was acquired but updating invitation state failed; please retry with the same Idempotency-Key",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    null,
                    e);
        } catch (DataAccessException e) {
            logger.error("Failed to promote PREPARING invitationId={} to PENDING after lock acquisition",
                    preparing.getId());
            throw new DownstreamServiceException(
                    "Invitation lock was acquired but updating invitation state failed; please retry with the same Idempotency-Key",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    null,
                    e);
        }
    }

    /**
     * Allows the invited carer to {@code ACCEPT} or {@code DECLINE} a pending invitation (#40, #43, PF-14).
     *
     * <p>Deliberately avoids holding a database transaction across the remote
     * {@code booking-orchestration-service} call during {@code ACCEPT}. If orchestration succeeds
     * and the subsequent local commit fails, surfaces {@code 500 outcome=UNKNOWN} rather than
     * claiming the invitation stayed pending.
     */
    public Invitation respondToInvitation(
            SanitasPrincipal principal,
            UUID invitationId,
            InvitationDecision decision,
            String rawReason,
            String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(invitationId, "invitationId must not be null");
        Objects.requireNonNull(decision, "decision must not be null");

        if (!principal.isCarer()) {
            throw new DomainForbiddenException("Only the invited carer may respond to an invitation");
        }
        UUID callerOrgId = principal.requireOrgId();
        UUID callerCarerId = principal.requireCarerId();
        String actor = principal.auditActor();

        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String normalizedReason = normalizeOptionalText(rawReason);
        String fingerprint = buildRespondFingerprint(
                callerOrgId, callerCarerId, invitationId, decision, normalizedReason);

        Instant now = Instant.now(clock);

        RespondPreparation prep = transactionOperations.execute(status -> {
            if (idempotencyKey != null) {
                Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
                if (existing.isPresent()) {
                    if (!existing.get().matches(OPERATION_RESPOND, fingerprint)) {
                        throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
                    }
                    Invitation replayed = invitationRepository.findById(existing.get().getInvitationId())
                            .orElseThrow(() -> new ResourceNotFoundException(
                                    "Invitation not found: " + existing.get().getInvitationId()));
                    requireCanRespondToInvitation(principal, replayed);
                    return RespondPreparation.replayed(replayed);
                }
            }

            Invitation invitation = invitationRepository.findById(invitationId)
                    .filter(inv -> inv.getStatus().isVisible())
                    .orElseThrow(() -> new ResourceNotFoundException("Invitation not found: " + invitationId));
            requireCanRespondToInvitation(principal, invitation);

            if (invitation.getStatus() == InvitationStatus.EXPIRED) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.INVITATION_EXPIRED,
                        "Invitation has expired");
            }
            if (!invitation.isPending()) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.INVITATION_NOT_PENDING,
                        "Invitation is no longer pending (status=" + invitation.getStatus() + ")");
            }
            if (!invitation.getExpiresAt().isAfter(now)) {
                invitation.setStatus(InvitationStatus.EXPIRED);
                invitation.setLockReleasePending(true);
                invitation.setUpdatedAt(now);
                invitation.setUpdatedBy(SYSTEM_ACTOR);
                Invitation expiredSaved = invitationRepository.saveAndFlush(invitation);
                return RespondPreparation.expiredNow(expiredSaved);
            }
            return RespondPreparation.ready(invitation);
        });

        if (prep.replayed() != null) {
            return prep.replayed();
        }
        if (prep.expiredNow() != null) {
            publishExpired(prep.expiredNow(), now);
            releaseLockBestEffort(prep.expiredNow());
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.INVITATION_EXPIRED,
                    "Invitation has expired");
        }

        if (decision == InvitationDecision.DECLINE) {
            DeclineCommitResult result = transactionOperations.execute(status -> {
                if (idempotencyKey != null) {
                    Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
                    if (existing.isPresent()) {
                        if (!existing.get().matches(OPERATION_RESPOND, fingerprint)) {
                            throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
                        }
                        Invitation replayed = invitationRepository.findById(existing.get().getInvitationId())
                                .orElseThrow(() -> new ResourceNotFoundException(
                                        "Invitation not found: " + existing.get().getInvitationId()));
                        requireCanRespondToInvitation(principal, replayed);
                        return DeclineCommitResult.replayed(replayed);
                    }
                }

                Invitation invitation = invitationRepository.findById(invitationId)
                        .filter(inv -> inv.getStatus().isVisible())
                        .orElseThrow(() -> new ResourceNotFoundException("Invitation not found: " + invitationId));
                requireCanRespondToInvitation(principal, invitation);

                if (invitation.getStatus() == InvitationStatus.EXPIRED) {
                    throw DomainConflictException.withReasonCode(
                            ConflictReasonCodes.INVITATION_EXPIRED,
                            "Invitation has expired");
                }
                if (!invitation.isPending()) {
                    throw DomainConflictException.withReasonCode(
                            ConflictReasonCodes.INVITATION_NOT_PENDING,
                            "Invitation is no longer pending (status=" + invitation.getStatus() + ")");
                }
                if (!invitation.getExpiresAt().isAfter(now)) {
                    invitation.setStatus(InvitationStatus.EXPIRED);
                    invitation.setLockReleasePending(true);
                    invitation.setUpdatedAt(now);
                    invitation.setUpdatedBy(SYSTEM_ACTOR);
                    return DeclineCommitResult.expiredNow(invitationRepository.saveAndFlush(invitation));
                }

                invitation.setStatus(InvitationStatus.DECLINED);
                invitation.setLockReleasePending(true);
                invitation.setRespondedAt(now);
                invitation.setResponseReason(normalizedReason);
                invitation.setUpdatedAt(now);
                invitation.setUpdatedBy(actor);
                Invitation saved = invitationRepository.saveAndFlush(invitation);

                if (idempotencyKey != null) {
                    idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                            idempotencyKey, OPERATION_RESPOND, saved.getId(), fingerprint, now));
                }
                return DeclineCommitResult.declined(saved);
            });

            if (result.replayed() != null) {
                return result.replayed();
            }
            if (result.expiredNow() != null) {
                publishExpired(result.expiredNow(), now);
                releaseLockBestEffort(result.expiredNow());
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.INVITATION_EXPIRED,
                        "Invitation has expired");
            }

            publishDeclined(result.declined(), now, actor);
            releaseLockBestEffort(result.declined());
            logger.info("Carer declined invitationId={} for bookingId={}",
                    result.declined().getId(), result.declined().getBookingId());
            return result.declined();
        }

        // ACCEPT: verify current shift terms directly from booking-service before orchestrating so
        // Kafka lag cannot book a carer on changed/worsened terms (Finding 2), and reconcile to
        // ACCEPTED if this carer is already booked on the shift (Finding 5).
        Invitation ready = prep.ready();
        boolean alreadyBookedForThisCarer = verifyShiftBeforeAccept(ready, now);

        if (!alreadyBookedForThisCarer) {
            String orchestratorKey = deriveOrchestratorAcceptKey(invitationId, idempotencyKey);
            try {
                orchestrationClient.assignCarer(ready.getBookingId(), ready.getCarerId(), orchestratorKey);
            } catch (DownstreamServiceException assignEx) {
                if (assignEx.getStatusCode() == HttpStatus.CONFLICT.value()
                        && ConflictReasonCodes.SHIFT_NOT_OPEN.equals(assignEx.getReasonCode())) {
                    BookingSummary current = loadBookingOrNull(ready.getBookingId());
                    if (current != null
                            && "BOOKED".equals(current.status())
                            && ready.getCarerId().equals(current.assignedCarerId())) {
                        if (hasCommittedAvailabilityBlockSafely(ready.getCarerId(), ready.getBookingId())) {
                            logger.info("Booking {} is already settled (BOOKED with availability block) for invited carer; reconciling invitationId={} to ACCEPTED",
                                    ready.getBookingId(), invitationId);
                        } else {
                            logger.error("Booking {} is BOOKED for invited carer without a confirmed availability block; surfacing UNKNOWN outcome for invitationId={}",
                                    ready.getBookingId(), invitationId);
                            throw new DownstreamServiceException(
                                    "Shift assignment is unfinished or being rolled back. Please verify shift status before retrying.",
                                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                                    true,
                                    null,
                                    assignEx);
                        }
                    } else {
                        throw assignEx;
                    }
                } else {
                    throw assignEx;
                }
            }
        }

        Instant acceptedAt = Instant.now(clock);
        AcceptCommitResult acceptResult = commitAcceptedInvitation(
                principal, invitationId, normalizedReason, idempotencyKey, fingerprint, actor, acceptedAt);

        if (acceptResult.replayed() != null) {
            return acceptResult.replayed();
        }

        if (!acceptResult.alreadyAccepted()) {
            publishAccepted(acceptResult.accepted(), acceptedAt, actor);
        }
        if (acceptResult.accepted().isLockReleasePending()) {
            releaseLockBestEffort(acceptResult.accepted());
        }

        // Supersede competing PENDING invitations AFTER committing ACCEPTED, one row at a time via
        // transitionPendingIfEligible so concurrent BookingBooked consumer updates never roll back
        // the carer's accepted invitation (Finding 1). Any unexpected error here is logged without
        // failing the already-committed accept because BookingEventConsumer supersedes them too (Finding 8).
        int supersededCount = 0;
        try {
            supersededCount = supersedePendingInvitationsForBookedShift(
                    acceptResult.accepted().getBookingId(),
                    acceptResult.accepted().getCarerId(),
                    null);
        } catch (RuntimeException e) {
            logger.warn("Post-accept competing invitation superseding failed for bookingId={} (BookingBooked consumer will reconcile); exception type: {}",
                    acceptResult.accepted().getBookingId(), e.getClass().getSimpleName());
        }
        logger.info("Carer accepted invitationId={} for bookingId={} (superseded {} competing)",
                acceptResult.accepted().getId(),
                acceptResult.accepted().getBookingId(),
                supersededCount);
        return acceptResult.accepted();
    }

    /**
     * Checks live booking terms against the invitation's offered snapshot before calling orchestration.
     *
     * @return {@code true} if the shift is already settled ({@code BOOKED} for this invited carer
     *         with a committed availability block in {@code carer-service}, so orchestration can be skipped),
     *         {@code false} if the request should continue to orchestration
     */
    private boolean verifyShiftBeforeAccept(Invitation invitation, Instant now) {
        BookingSummary currentBooking;
        try {
            currentBooking = bookingLookupClient.getBooking(invitation.getBookingId());
        } catch (DownstreamServiceException e) {
            if (e.getStatusCode() == HttpStatus.FORBIDDEN.value()) {
                // booking-service hides CANCELLED or other-carer BOOKED shifts from CARER callers with 403;
                // let booking-orchestration-service load it via internal:reconcile and return 409 SHIFT_NOT_OPEN.
                return false;
            }
            throw e;
        }

        if ("BOOKED".equals(currentBooking.status())
                && invitation.getCarerId().equals(currentBooking.assignedCarerId())) {
            // Only treat as already settled if the carer's availability block is committed too (Finding 7).
            // Without a block, continue to orchestration with the usual key so a retry completes or rolls back safely.
            return hasCommittedAvailabilityBlock(invitation.getCarerId(), invitation.getBookingId());
        }
        if (!"OPEN".equals(currentBooking.status())) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "Shift is no longer open");
        }
        if (hasShiftTermsWorsenedOrChanged(invitation, currentBooking)) {
            Invitation withdrawn = transitionPendingIfEligible(
                    invitation.getId(),
                    inv -> true,
                    inv -> {
                        inv.setStatus(InvitationStatus.WITHDRAWN);
                        inv.setLockReleasePending(true);
                        inv.setRespondedAt(now);
                        inv.setResponseReason(REASON_SHIFT_TERMS_MODIFIED);
                        inv.setUpdatedAt(now);
                        inv.setUpdatedBy(SYSTEM_ACTOR);
                    });
            if (withdrawn != null) {
                publishWithdrawn(withdrawn, now, InvitationWithdrawalReason.SHIFT_TERMS_MODIFIED, SYSTEM_ACTOR);
                releaseLockBestEffort(withdrawn);
            }
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.INVITATION_NOT_PENDING,
                    "Shift terms changed since this invitation was sent; invitation has been withdrawn");
        }
        return false;
    }

    private BookingSummary loadBookingOrNull(UUID bookingId) {
        try {
            return bookingLookupClient.getBooking(bookingId);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean hasCommittedAvailabilityBlock(UUID carerId, UUID bookingId) {
        List<AvailabilityBlockSummary> blocks = carerLookupClient.getAvailabilityBlocks(carerId);
        return blocks != null && blocks.stream().anyMatch(block -> bookingId.equals(block.bookingId()));
    }

    private boolean hasCommittedAvailabilityBlockSafely(UUID carerId, UUID bookingId) {
        try {
            return hasCommittedAvailabilityBlock(carerId, bookingId);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean hasShiftTermsWorsenedOrChanged(Invitation invitation, BookingSummary booking) {
        if (invitation.getShiftTermsVersion() != null
                && booking.termsVersion() != null
                && !invitation.getShiftTermsVersion().equals(booking.termsVersion())) {
            return true;
        }
        if (invitation.getShiftStartTime() != null && !invitation.getShiftStartTime().equals(booking.startTime())) {
            return true;
        }
        if (invitation.getShiftEndTime() != null && !invitation.getShiftEndTime().equals(booking.endTime())) {
            return true;
        }
        if (invitation.getShiftLocation() != null && !invitation.getShiftLocation().equals(booking.location())) {
            return true;
        }
        return invitation.getOfferedHourlyRate() != null
                && booking.hourlyRate() != null
                && booking.hourlyRate().compareTo(invitation.getOfferedHourlyRate()) < 0;
    }

    /**
     * Commits ONLY the accepted invitation and its idempotency record in a dedicated transaction.
     * Once orchestration has confirmed the booking, this treats the confirmed booking as authoritative
     * even if a concurrent withdraw or expiry changed the invitation in the meantime (Finding 4),
     * retrying once on optimistic-lock version bump.
     */
    private AcceptCommitResult commitAcceptedInvitation(
            SanitasPrincipal principal,
            UUID invitationId,
            String normalizedReason,
            String idempotencyKey,
            String fingerprint,
            String actor,
            Instant acceptedAt) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return transactionOperations.execute(status -> {
                    if (idempotencyKey != null) {
                        Optional<InvitationIdempotencyRecord> existing =
                                idempotencyRecordRepository.findById(idempotencyKey);
                        if (existing.isPresent()) {
                            if (!existing.get().matches(OPERATION_RESPOND, fingerprint)) {
                                throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
                            }
                            Invitation replayed = invitationRepository.findById(existing.get().getInvitationId())
                                    .orElseThrow(() -> new ResourceNotFoundException(
                                            "Invitation not found: " + existing.get().getInvitationId()));
                            requireCanRespondToInvitation(principal, replayed);
                            return AcceptCommitResult.replayed(replayed);
                        }
                    }

                    Invitation invitation = invitationRepository.findById(invitationId)
                            .orElseThrow(() -> new DownstreamServiceException(
                                    "Shift was assigned but invitation record could not be loaded; manual verification required",
                                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                                    true,
                                    null,
                                    null));

                    if (invitation.getStatus() == InvitationStatus.ACCEPTED) {
                        if (idempotencyKey != null) {
                            idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                                    idempotencyKey, OPERATION_RESPOND, invitation.getId(), fingerprint, acceptedAt));
                        }
                        return AcceptCommitResult.alreadyAccepted(invitation);
                    }

                    if (!invitation.isPending()) {
                        logger.warn("Invitation {} changed to {} during in-flight accept after booking succeeded; recording ACCEPTED to match confirmed shift",
                                invitationId, invitation.getStatus());
                    }

                    invitation.setStatus(InvitationStatus.ACCEPTED);
                    invitation.setLockReleasePending(true);
                    invitation.setRespondedAt(acceptedAt);
                    invitation.setResponseReason(normalizedReason);
                    invitation.setUpdatedAt(acceptedAt);
                    invitation.setUpdatedBy(actor);
                    Invitation saved = invitationRepository.saveAndFlush(invitation);

                    if (idempotencyKey != null) {
                        idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                                idempotencyKey, OPERATION_RESPOND, saved.getId(), fingerprint, acceptedAt));
                    }
                    return AcceptCommitResult.accepted(saved);
                });
            } catch (OptimisticLockException | DataAccessException e) {
                boolean isRetryableRace = e instanceof DataIntegrityViolationException
                        || e instanceof OptimisticLockingFailureException
                        || e instanceof OptimisticLockException;
                if (isRetryableRace && idempotencyKey != null) {
                    Invitation winner = findReplayedInvitationIfMatching(
                            principal, idempotencyKey, OPERATION_RESPOND, fingerprint, true);
                    if (winner != null) {
                        return AcceptCommitResult.replayed(winner);
                    }
                }
                if (attempt == 1 && (e instanceof OptimisticLockingFailureException || e instanceof OptimisticLockException)) {
                    logger.info("Retrying ACCEPTED commit for invitationId={} after concurrent version update", invitationId);
                    continue;
                }
                logger.error("Critical: shift assigned for invitationId={} but recording ACCEPTED failed", invitationId);
                throw new DownstreamServiceException(
                        "Shift was assigned but updating invitation state failed; manual verification required",
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        true,
                        null,
                        e);
            }
        }
        throw new DownstreamServiceException(
                "Shift was assigned but updating invitation state failed; manual verification required",
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                true,
                null,
                null);
    }

    /**
     * Withdraws a pending invitation on behalf of a facility manager or org admin (#41, #43, PF-15).
     */
    public Invitation withdrawInvitation(
            SanitasPrincipal principal,
            UUID invitationId,
            String rawReason,
            String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(invitationId, "invitationId must not be null");

        UUID callerOrgId = principal.requireOrgId();
        String actor = principal.auditActor();
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only organisation administrators or facility managers may withdraw invitations");
        }
        if (principal.isFacilityManager() && !principal.isOrgAdmin()) {
            principal.requireFacilityIds();
        }

        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String normalizedReason = normalizeOptionalText(rawReason);
        String fingerprint = buildWithdrawFingerprint(callerOrgId, invitationId, normalizedReason);
        Instant now = Instant.now(clock);

        WithdrawCommitResult result = transactionOperations.execute(status -> {
            if (idempotencyKey != null) {
                Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
                if (existing.isPresent()) {
                    if (!existing.get().matches(OPERATION_WITHDRAW, fingerprint)) {
                        throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
                    }
                    Invitation replayed = invitationRepository.findById(existing.get().getInvitationId())
                            .orElseThrow(() -> new ResourceNotFoundException(
                                    "Invitation not found: " + existing.get().getInvitationId()));
                    principal.requireCanManageFacility(replayed.getOrganisationId(), replayed.getFacilityId());
                    return WithdrawCommitResult.replayed(replayed);
                }
            }

            Invitation invitation = invitationRepository.findById(invitationId)
                    .filter(inv -> inv.getStatus().isVisible())
                    .orElseThrow(() -> new ResourceNotFoundException("Invitation not found: " + invitationId));
            principal.requireCanManageFacility(invitation.getOrganisationId(), invitation.getFacilityId());

            if (invitation.getStatus() == InvitationStatus.EXPIRED) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.INVITATION_EXPIRED,
                        "Invitation has expired");
            }
            if (!invitation.isPending()) {
                throw DomainConflictException.withReasonCode(
                        ConflictReasonCodes.INVITATION_NOT_PENDING,
                        "Invitation is no longer pending (status=" + invitation.getStatus() + ")");
            }
            if (!invitation.getExpiresAt().isAfter(now)) {
                invitation.setStatus(InvitationStatus.EXPIRED);
                invitation.setLockReleasePending(true);
                invitation.setUpdatedAt(now);
                invitation.setUpdatedBy(SYSTEM_ACTOR);
                return WithdrawCommitResult.expiredNow(invitationRepository.saveAndFlush(invitation));
            }

            invitation.setStatus(InvitationStatus.WITHDRAWN);
            invitation.setLockReleasePending(true);
            invitation.setRespondedAt(now);
            invitation.setResponseReason(normalizedReason);
            invitation.setUpdatedAt(now);
            invitation.setUpdatedBy(actor);
            Invitation saved = invitationRepository.saveAndFlush(invitation);

            if (idempotencyKey != null) {
                idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                        idempotencyKey, OPERATION_WITHDRAW, saved.getId(), fingerprint, now));
            }
            return WithdrawCommitResult.withdrawn(saved);
        });

        if (result.replayed() != null) {
            return result.replayed();
        }
        if (result.expiredNow() != null) {
            publishExpired(result.expiredNow(), now);
            releaseLockBestEffort(result.expiredNow());
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.INVITATION_EXPIRED,
                    "Invitation has expired");
        }

        publishWithdrawn(result.withdrawn(), now, InvitationWithdrawalReason.FACILITY_WITHDRAWN, actor);
        releaseLockBestEffort(result.withdrawn());
        logger.info("Withdrew invitationId={} for bookingId={}",
                result.withdrawn().getId(), result.withdrawn().getBookingId());
        return result.withdrawn();
    }

    /**
     * Expires all overdue {@code PENDING} invitations ({@code expiresAt <= now}) in isolated
     * per-invitation transactions so a concurrent user update on one row never aborts the batch (#41).
     */
    public int expireOverdueInvitationsBatch() {
        Instant now = Instant.now(clock);
        List<Invitation> candidates = invitationRepository
                .findByStatusAndExpiresAtLessThanEqual(InvitationStatus.PENDING, now);
        if (candidates.isEmpty()) {
            return 0;
        }

        int expiredCount = 0;
        boolean releaseInline = true;
        for (Invitation candidate : candidates) {
            Invitation transitioned = transitionPendingIfEligible(
                    candidate.getId(),
                    inv -> !inv.getExpiresAt().isAfter(now),
                    inv -> {
                        inv.setStatus(InvitationStatus.EXPIRED);
                        inv.setLockReleasePending(true);
                        inv.setUpdatedAt(now);
                        inv.setUpdatedBy(SYSTEM_ACTOR);
                    });
            if (transitioned != null) {
                publishExpired(transitioned, now);
                if (releaseInline && releaseLockWithOutcome(transitioned) == LockCallOutcome.UNREACHABLE) {
                    releaseInline = false;
                }
                expiredCount++;
            }
        }
        return expiredCount;
    }

    /**
     * Cleans up {@code PREPARING} invitations stuck past {@code preparingTimeout} (#80):
     * transitions {@code invitation_db} to {@code ABORTED} (with {@code lockReleasePending = true})
     * and deletes any associated idempotency record <em>before</em> calling {@code booking-service}
     * to release the lock (leaving a release tombstone if no lock exists yet, then deleting the
     * {@code ABORTED} row once release is confirmed).
     */
    public int cleanupStuckPreparingInvitationsBatch() {
        Instant now = Instant.now(clock);
        Instant cutoff = now.minus(preparingTimeout);
        List<Invitation> stuck = invitationRepository.findByStatusAndCreatedAtLessThanEqual(
                InvitationStatus.PREPARING, cutoff, PageRequest.of(0, lockMaintenanceBatchSize));
        if (stuck.isEmpty()) {
            return 0;
        }

        int cleanedCount = 0;
        boolean bookingServiceReachable = true;
        for (Invitation candidate : stuck) {
            Invitation aborted;
            try {
                aborted = transactionOperations.execute(status -> {
                    Invitation current = invitationRepository.findById(candidate.getId()).orElse(null);
                    if (current == null
                            || current.getStatus() != InvitationStatus.PREPARING
                            || current.getCreatedAt().isAfter(cutoff)) {
                        return null;
                    }
                    idempotencyRecordRepository.deleteByInvitationId(current.getId());
                    current.setStatus(InvitationStatus.ABORTED);
                    current.setLockReleasePending(true);
                    current.setUpdatedAt(now);
                    current.setUpdatedBy(SYSTEM_ACTOR);
                    return invitationRepository.saveAndFlush(current);
                });
            } catch (OptimisticLockingFailureException | OptimisticLockException e) {
                logger.info("Skipping stuck PREPARING cleanup for invitationId={} (modified concurrently)",
                        candidate.getId());
                aborted = null;
            }
            if (aborted != null) {
                if (bookingServiceReachable
                        && releaseLockWithOutcome(aborted) == LockCallOutcome.UNREACHABLE) {
                    bookingServiceReachable = false;
                }
                cleanedCount++;
            }
        }
        return cleanedCount;
    }

    /**
     * Retries releasing locks on {@code booking-service} for ended or aborted invitations whose
     * release is pending (or whose {@code lockSynced} is still true after an older instance ended
     * the invitation). Bounded per tick and stops early when {@code booking-service} is unreachable (#80).
     */
    public int retryPendingLockReleasesBatch() {
        List<Invitation> pendingReleases = invitationRepository.findInvitationsNeedingLockRelease(
                InvitationStatus.ACTIVE_STATUSES, PageRequest.of(0, lockMaintenanceBatchSize));
        if (pendingReleases.isEmpty()) {
            return 0;
        }

        int releasedCount = 0;
        for (Invitation invitation : pendingReleases) {
            if (invitation.getStatus() == InvitationStatus.PREPARING
                    || invitation.getStatus() == InvitationStatus.PENDING) {
                continue;
            }
            LockCallOutcome outcome = releaseLockWithOutcome(invitation);
            if (outcome == LockCallOutcome.SUCCESS) {
                releasedCount++;
            } else if (outcome == LockCallOutcome.UNREACHABLE) {
                logger.warn("Stopping lock release batch early because booking-service is unreachable");
                break;
            }
        }
        return releasedCount;
    }

    /**
     * Backfills locks on {@code booking-service} for pre-existing {@code PENDING} invitations that
     * were created before locks existed ({@code lockSynced = false}, {@code expiresAt > now}) using
     * M2M-only {@code internal:invitation-lock} authentication. Bounded per tick and stops early
     * when {@code booking-service} is unreachable (#80).
     */
    public int backfillMissingInvitationLocksBatch() {
        Instant now = Instant.now(clock);
        List<Invitation> candidates = invitationRepository.findByStatusAndLockSyncedFalseAndExpiresAtAfter(
                InvitationStatus.PENDING, now, PageRequest.of(0, lockMaintenanceBatchSize));
        if (candidates.isEmpty()) {
            return 0;
        }

        int backfilledCount = 0;
        for (Invitation candidate : candidates) {
            try {
                bookingLockClient.backfillLock(
                        candidate.getId(),
                        candidate.getBookingId(),
                        candidate.getCarerId(),
                        candidate.getExpiresAt());
            } catch (DownstreamServiceException ex) {
                if (isBookingServiceUnreachable(ex)) {
                    logger.warn("Stopping lock backfill batch early because booking-service is unreachable (HTTP {})",
                            ex.getStatusCode());
                    break;
                }
                logger.warn("Invitation lock backfill refused for invitationId={} bookingId={} (HTTP {}, reasonCode={}); will retry on next tick",
                        candidate.getId(), candidate.getBookingId(), ex.getStatusCode(), ex.getReasonCode());
                continue;
            } catch (RuntimeException ex) {
                logger.warn("Stopping lock backfill batch early after unexpected failure; exception type: {}",
                        ex.getClass().getSimpleName());
                break;
            }

            try {
                Boolean marked = transactionOperations.execute(status -> {
                    Invitation current = invitationRepository.findById(candidate.getId()).orElse(null);
                    if (current == null || !current.isPending() || current.isLockSynced()) {
                        return Boolean.FALSE;
                    }
                    current.setLockSynced(true);
                    invitationRepository.saveAndFlush(current);
                    return Boolean.TRUE;
                });
                if (Boolean.TRUE.equals(marked)) {
                    backfilledCount++;
                }
            } catch (OptimisticLockingFailureException | OptimisticLockException e) {
                logger.info("Skipping lockSynced update for invitationId={} after backfill (modified concurrently)",
                        candidate.getId());
            }
        }
        return backfilledCount;
    }

    private boolean releaseLockBestEffort(Invitation invitation) {
        return releaseLockWithOutcome(invitation) == LockCallOutcome.SUCCESS;
    }

    private LockCallOutcome releaseLockWithOutcome(Invitation invitation) {
        try {
            bookingLockClient.releaseLock(
                    invitation.getId(), invitation.getBookingId(), invitation.getCarerId());
        } catch (DownstreamServiceException e) {
            boolean unreachable = isBookingServiceUnreachable(e);
            logger.warn("Invitation lock release failed for invitationId={} bookingId={} (HTTP {}, unreachable={}; scheduler will retry)",
                    invitation.getId(), invitation.getBookingId(), e.getStatusCode(), unreachable);
            return unreachable ? LockCallOutcome.UNREACHABLE : LockCallOutcome.REFUSED;
        } catch (RuntimeException e) {
            logger.warn("Invitation lock release failed for invitationId={} bookingId={} (scheduler will retry); exception type: {}",
                    invitation.getId(), invitation.getBookingId(), e.getClass().getSimpleName());
            return LockCallOutcome.UNREACHABLE;
        }
        clearLockReleasePending(invitation.getId());
        return LockCallOutcome.SUCCESS;
    }

    private static boolean isBookingServiceUnreachable(DownstreamServiceException ex) {
        int code = ex.getStatusCode();
        return ex.isUnknownOutcome()
                || code >= 500
                || code == HttpStatus.REQUEST_TIMEOUT.value();
    }

    private void clearLockReleasePending(UUID invitationId) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                transactionOperations.execute(status -> {
                    Invitation current = invitationRepository.findById(invitationId).orElse(null);
                    if (current == null) {
                        return null;
                    }
                    if (current.getStatus() == InvitationStatus.ABORTED) {
                        invitationRepository.delete(current);
                        invitationRepository.flush();
                        return null;
                    }
                    if (current.isLockReleasePending() || current.isLockSynced()) {
                        current.setLockReleasePending(false);
                        current.setLockSynced(false);
                        invitationRepository.saveAndFlush(current);
                    }
                    return null;
                });
                return;
            } catch (OptimisticLockingFailureException | OptimisticLockException e) {
                if (attempt == 2) {
                    logger.warn("Could not clear lockReleasePending for invitationId={} after lock release (scheduler will retry idempotently)",
                            invitationId);
                }
            } catch (RuntimeException e) {
                logger.warn("Could not clear lockReleasePending for invitationId={} after lock release (scheduler will retry idempotently); exception type: {}",
                        invitationId, e.getClass().getSimpleName());
                return;
            }
        }
    }

    /**
     * Supersedes competing {@code PENDING} invitations for a shift that has been booked (#41 / Q-04).
     * Skips {@code bookedCarerId} so an in-flight {@code ACCEPT} for the winning carer cannot race
     * with {@code BookingBooked} consumption, and skips invitations created after {@code eventOccurredAt}
     * so replaying historical events cannot supersede newer valid invitations (Finding 3).
     */
    public int supersedePendingInvitationsForBookedShift(UUID bookingId, UUID bookedCarerId) {
        return supersedePendingInvitationsForBookedShift(bookingId, bookedCarerId, null);
    }

    public int supersedePendingInvitationsForBookedShift(
            UUID bookingId, UUID bookedCarerId, Instant eventOccurredAt) {
        Objects.requireNonNull(bookingId, "bookingId must not be null");
        Instant now = Instant.now(clock);
        List<Invitation> active = invitationRepository.findByBookingIdAndStatusIn(
                bookingId, InvitationStatus.ACTIVE_STATUSES);
        if (active.isEmpty()) {
            return 0;
        }

        int supersededCount = 0;
        for (Invitation candidate : active) {
            if (bookedCarerId != null && bookedCarerId.equals(candidate.getCarerId())) {
                continue;
            }
            if (isEventOlderThanInvitation(eventOccurredAt, candidate)) {
                continue;
            }
            InvalidationResult result = invalidateActiveIfEligible(
                    candidate.getId(),
                    inv -> (bookedCarerId == null || !bookedCarerId.equals(inv.getCarerId()))
                            && !isEventOlderThanInvitation(eventOccurredAt, inv),
                    inv -> {
                        inv.setStatus(InvitationStatus.SUPERSEDED);
                        inv.setLockReleasePending(true);
                        inv.setUpdatedAt(now);
                        inv.setUpdatedBy(SYSTEM_ACTOR);
                    },
                    now);
            if (result != null) {
                if (result.endedPending() != null) {
                    publishSuperseded(result.endedPending(), now);
                }
                // Shift is now BOOKED (no longer open); leave lock release to the background job so
                // accepting or consuming BookingBooked never blocks on up to 20 sequential HTTP calls.
                supersededCount++;
            }
        }
        if (supersededCount > 0) {
            logger.info("Superseded/aborted {} competing active invitation(s) for booked bookingId={}",
                    supersededCount, bookingId);
        }
        return supersededCount;
    }

    /**
     * Withdraws all {@code PENDING} invitations (and aborts {@code PREPARING} invitations) created on
     * or before {@code eventOccurredAt} when a booking is cancelled (#41, #80).
     */
    public int withdrawPendingInvitationsForCancelledBooking(UUID bookingId) {
        return withdrawPendingInvitationsForCancelledBooking(bookingId, null);
    }

    public int withdrawPendingInvitationsForCancelledBooking(UUID bookingId, Instant eventOccurredAt) {
        Objects.requireNonNull(bookingId, "bookingId must not be null");
        Instant now = Instant.now(clock);
        List<Invitation> active = invitationRepository.findByBookingIdAndStatusIn(
                bookingId, InvitationStatus.ACTIVE_STATUSES);
        if (active.isEmpty()) {
            return 0;
        }

        int withdrawnCount = 0;
        for (Invitation candidate : active) {
            if (isEventOlderThanInvitation(eventOccurredAt, candidate)) {
                continue;
            }
            InvalidationResult result = invalidateActiveIfEligible(
                    candidate.getId(),
                    inv -> !isEventOlderThanInvitation(eventOccurredAt, inv),
                    inv -> {
                        inv.setStatus(InvitationStatus.WITHDRAWN);
                        inv.setLockReleasePending(true);
                        inv.setRespondedAt(now);
                        inv.setResponseReason(REASON_BOOKING_CANCELLED);
                        inv.setUpdatedAt(now);
                        inv.setUpdatedBy(SYSTEM_ACTOR);
                    },
                    now);
            if (result != null) {
                if (result.endedPending() != null) {
                    publishWithdrawn(result.endedPending(), now, InvitationWithdrawalReason.BOOKING_CANCELLED, SYSTEM_ACTOR);
                }
                // Shift is CANCELLED (no longer open); background job releases locks in bounded batches.
                withdrawnCount++;
            }
        }
        if (withdrawnCount > 0) {
            logger.info("Withdrew/aborted {} active invitation(s) for cancelled bookingId={}", withdrawnCount, bookingId);
        }
        return withdrawnCount;
    }

    /**
     * Withdraws {@code PENDING} invitations (and aborts {@code PREPARING} invitations) when a booking
     * undergoes a material modification ({@code startTime}, {@code endTime}, {@code location},
     * {@code latitude}, {@code longitude}, {@code grade}, {@code requiredQualifications}, {@code shift},
     * or a lower {@code hourlyRate} than the invitation's {@code offeredHourlyRate}). Non-material notes
     * ({@code specialRequirements}), higher rates, and historical events older than the invitation leave
     * active invitations untouched (#41, #80).
     */
    public int withdrawPendingInvitationsForMaterialModification(UUID bookingId, BookingChanges changes) {
        return withdrawPendingInvitationsForMaterialModification(bookingId, changes, null);
    }

    public int withdrawPendingInvitationsForMaterialModification(
            UUID bookingId, BookingChanges changes, Instant eventOccurredAt) {
        Objects.requireNonNull(bookingId, "bookingId must not be null");
        if (changes == null || changes.isEmpty()) {
            return 0;
        }
        boolean alwaysMaterial = isAlwaysMaterialChange(changes);
        if (!alwaysMaterial && changes.getHourlyRate() == null) {
            return 0;
        }

        Instant now = Instant.now(clock);
        List<Invitation> active = invitationRepository.findByBookingIdAndStatusIn(
                bookingId, InvitationStatus.ACTIVE_STATUSES);
        if (active.isEmpty()) {
            return 0;
        }

        int withdrawnCount = 0;
        boolean releaseInline = true;
        for (Invitation candidate : active) {
            if (isEventOlderThanInvitation(eventOccurredAt, candidate)
                    || !isMaterialForInvitation(candidate, changes, alwaysMaterial)) {
                continue;
            }
            InvalidationResult result = invalidateActiveIfEligible(
                    candidate.getId(),
                    inv -> !isEventOlderThanInvitation(eventOccurredAt, inv)
                            && isMaterialForInvitation(inv, changes, alwaysMaterial),
                    inv -> {
                        inv.setStatus(InvitationStatus.WITHDRAWN);
                        inv.setLockReleasePending(true);
                        inv.setRespondedAt(now);
                        inv.setResponseReason(REASON_SHIFT_TERMS_MODIFIED);
                        inv.setUpdatedAt(now);
                        inv.setUpdatedBy(SYSTEM_ACTOR);
                    },
                    now);
            if (result != null) {
                if (result.endedPending() != null) {
                    publishWithdrawn(result.endedPending(), now, InvitationWithdrawalReason.SHIFT_TERMS_MODIFIED, SYSTEM_ACTOR);
                    if (releaseInline && releaseLockWithOutcome(result.endedPending()) == LockCallOutcome.UNREACHABLE) {
                        releaseInline = false;
                    }
                }
                withdrawnCount++;
            }
        }
        if (withdrawnCount > 0) {
            logger.info("Withdrew/aborted {} active invitation(s) after material modification of bookingId={}",
                    withdrawnCount, bookingId);
        }
        return withdrawnCount;
    }

    private static boolean isEventOlderThanInvitation(Instant eventOccurredAt, Invitation invitation) {
        return eventOccurredAt != null
                && invitation.getCreatedAt() != null
                && eventOccurredAt.isBefore(invitation.getCreatedAt());
    }

    private InvalidationResult invalidateActiveIfEligible(
            UUID invitationId,
            java.util.function.Predicate<Invitation> eligibilityCheck,
            java.util.function.Consumer<Invitation> pendingMutator,
            Instant now) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return transactionOperations.execute(status -> {
                    Invitation current = invitationRepository.findById(invitationId).orElse(null);
                    if (current == null || !eligibilityCheck.test(current)) {
                        return null;
                    }
                    if (current.getStatus() == InvitationStatus.PREPARING) {
                        idempotencyRecordRepository.deleteByInvitationId(current.getId());
                        current.setStatus(InvitationStatus.ABORTED);
                        current.setLockReleasePending(true);
                        current.setUpdatedAt(now);
                        current.setUpdatedBy(SYSTEM_ACTOR);
                        return InvalidationResult.aborted(invitationRepository.saveAndFlush(current));
                    }
                    if (current.isPending()) {
                        pendingMutator.accept(current);
                        return InvalidationResult.endedPending(invitationRepository.saveAndFlush(current));
                    }
                    return null;
                });
            } catch (OptimisticLockingFailureException | OptimisticLockException e) {
                if (attempt == 3) {
                    logger.warn("Skipping concurrent invalidation on invitationId={} after 3 optimistic-lock retries",
                            invitationId);
                    return null;
                }
            }
        }
        return null;
    }

    private Invitation transitionPendingIfEligible(
            UUID invitationId,
            java.util.function.Predicate<Invitation> eligibilityCheck,
            java.util.function.Consumer<Invitation> mutator) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return transactionOperations.execute(status -> {
                    Invitation current = invitationRepository.findById(invitationId).orElse(null);
                    if (current == null || !current.isPending() || !eligibilityCheck.test(current)) {
                        return null;
                    }
                    mutator.accept(current);
                    return invitationRepository.saveAndFlush(current);
                });
            } catch (OptimisticLockingFailureException | OptimisticLockException e) {
                if (attempt == 3) {
                    logger.info("Skipping concurrent transition on invitationId={} (already modified concurrently)",
                            invitationId);
                    return null;
                }
            }
        }
        return null;
    }

    private Invitation findReplayedInvitationIfMatching(
            SanitasPrincipal principal,
            String idempotencyKey,
            String operation,
            String fingerprint,
            boolean carerRespond) {
        return transactionOperations.execute(status -> {
            Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isEmpty() || !existing.get().matches(operation, fingerprint)) {
                return null;
            }
            Invitation replayed = invitationRepository.findById(existing.get().getInvitationId()).orElse(null);
            if (replayed == null) {
                return null;
            }
            if (carerRespond) {
                requireCanRespondToInvitation(principal, replayed);
            } else {
                principal.requireCanManageFacility(replayed.getOrganisationId(), replayed.getFacilityId());
            }
            return replayed;
        });
    }

    private static boolean isAlwaysMaterialChange(BookingChanges changes) {
        return ShiftTermsPolicy.isAlwaysMaterialChange(changes);
    }

    private static boolean isMaterialForInvitation(
            Invitation invitation, BookingChanges changes, boolean alwaysMaterial) {
        if (alwaysMaterial) {
            return true;
        }
        return ShiftTermsPolicy.isRateLowered(changes, invitation.getOfferedHourlyRate());
    }

    private List<Invitation> expireOverdueInvitations(UUID bookingId, Instant now) {
        List<Invitation> overdue = invitationRepository
                .findByBookingIdAndStatus(bookingId, InvitationStatus.PENDING).stream()
                .filter(invitation -> !invitation.getExpiresAt().isAfter(now))
                .toList();
        if (overdue.isEmpty()) {
            return overdue;
        }
        overdue.forEach(invitation -> {
            invitation.setStatus(InvitationStatus.EXPIRED);
            invitation.setLockReleasePending(true);
            invitation.setUpdatedAt(now);
            invitation.setUpdatedBy(SYSTEM_ACTOR);
        });
        // Flush before inserting: the pending-invitation unique index must see the old rows as expired
        return invitationRepository.saveAllAndFlush(overdue);
    }

    private void publishAccepted(Invitation invitation, Instant respondedAt, String actor) {
        kafkaTemplate.send(
                INVITATION_EVENTS_TOPIC,
                invitation.getId().toString(),
                new InvitationAccepted(
                        invitation.getId(),
                        invitation.getBookingId(),
                        invitation.getCarerId(),
                        invitation.getOrganisationId(),
                        invitation.getFacilityId(),
                        respondedAt,
                        invitation.aggregateVersion(),
                        actor));
    }

    private void publishDeclined(Invitation invitation, Instant respondedAt, String actor) {
        kafkaTemplate.send(
                INVITATION_EVENTS_TOPIC,
                invitation.getId().toString(),
                new InvitationDeclined(
                        invitation.getId(),
                        invitation.getBookingId(),
                        invitation.getCarerId(),
                        invitation.getOrganisationId(),
                        invitation.getFacilityId(),
                        respondedAt,
                        invitation.aggregateVersion(),
                        actor));
    }

    private void publishWithdrawn(
            Invitation invitation, Instant withdrawnAt, InvitationWithdrawalReason reasonCode, String actor) {
        kafkaTemplate.send(
                INVITATION_EVENTS_TOPIC,
                invitation.getId().toString(),
                new InvitationWithdrawn(
                        invitation.getId(),
                        invitation.getBookingId(),
                        invitation.getCarerId(),
                        invitation.getOrganisationId(),
                        invitation.getFacilityId(),
                        withdrawnAt,
                        reasonCode,
                        invitation.aggregateVersion(),
                        actor));
    }

    private void publishSuperseded(Invitation invitation, Instant supersededAt) {
        kafkaTemplate.send(
                INVITATION_EVENTS_TOPIC,
                invitation.getId().toString(),
                new InvitationSuperseded(
                        invitation.getId(),
                        invitation.getBookingId(),
                        invitation.getCarerId(),
                        invitation.getOrganisationId(),
                        invitation.getFacilityId(),
                        supersededAt,
                        InvitationSupersedeReason.SHIFT_BOOKED,
                        invitation.aggregateVersion(),
                        SYSTEM_ACTOR));
    }

    private void publishExpired(Invitation invitation, Instant expiredAt) {
        kafkaTemplate.send(
                INVITATION_EVENTS_TOPIC,
                invitation.getId().toString(),
                new InvitationExpired(
                        invitation.getId(),
                        invitation.getBookingId(),
                        invitation.getCarerId(),
                        invitation.getOrganisationId(),
                        invitation.getFacilityId(),
                        expiredAt,
                        invitation.aggregateVersion(),
                        SYSTEM_ACTOR));
    }

    @Transactional(readOnly = true)
    public Invitation getInvitation(SanitasPrincipal principal, UUID invitationId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Invitation invitation = invitationRepository.findById(invitationId)
                .filter(inv -> inv.getStatus().isVisible())
                .orElseThrow(() -> new ResourceNotFoundException("Invitation not found: " + invitationId));
        requireCanViewInvitation(principal, invitation);
        return invitation;
    }

    @Transactional(readOnly = true)
    public PageResponse<InvitationResponse> listCarerInvitations(
            SanitasPrincipal principal,
            UUID carerId,
            InvitationStatus status,
            int page,
            int size) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (status != null && !status.isVisible()) {
            throw new DomainValidationException("Status filter must be a public invitation status");
        }
        Pageable pageable = validatedPageable(page, size);
        UUID callerOrgId = principal.requireOrgId();

        Page<Invitation> results;
        if (principal.isOrgAdmin()) {
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationIdAndStatusIn(
                            carerId, callerOrgId, InvitationStatus.VISIBLE_STATUSES, pageable)
                    : invitationRepository.findByCarerIdAndOrganisationIdAndStatus(carerId, callerOrgId, status, pageable);
        } else if (principal.isFacilityManager()) {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationIdAndFacilityIdInAndStatusIn(
                            carerId, callerOrgId, allowedFacilities, InvitationStatus.VISIBLE_STATUSES, pageable)
                    : invitationRepository.findByCarerIdAndOrganisationIdAndFacilityIdInAndStatus(
                            carerId, callerOrgId, allowedFacilities, status, pageable);
        } else if (principal.isCarer()) {
            UUID callerCarerId = principal.requireCarerId();
            if (!callerCarerId.equals(carerId)) {
                throw new DomainForbiddenException("Carer caller can only view their own invitations");
            }
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationIdAndStatusIn(
                            carerId, callerOrgId, InvitationStatus.VISIBLE_STATUSES, pageable)
                    : invitationRepository.findByCarerIdAndOrganisationIdAndStatus(carerId, callerOrgId, status, pageable);
        } else {
            throw new DomainForbiddenException("Insufficient permissions to view carer invitations");
        }

        return toPageResponse(results, principal);
    }

    @Transactional(readOnly = true)
    public PageResponse<InvitationResponse> listShiftInvitations(
            SanitasPrincipal principal,
            UUID bookingId,
            InvitationStatus status,
            int page,
            int size) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (status != null && !status.isVisible()) {
            throw new DomainValidationException("Status filter must be a public invitation status");
        }
        Pageable pageable = validatedPageable(page, size);
        UUID callerOrgId = principal.requireOrgId();
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only organisation administrators or facility managers may view shift invitations");
        }

        // Verify caller owns the target booking/facility before exposing shift invitation list
        BookingSummary booking = bookingLookupClient.getBooking(bookingId);
        principal.requireCanManageFacility(booking.organisationId(), booking.facilityId());

        Page<Invitation> results;
        if (principal.isOrgAdmin()) {
            results = status == null
                    ? invitationRepository.findByBookingIdAndOrganisationIdAndStatusIn(
                            bookingId, callerOrgId, InvitationStatus.VISIBLE_STATUSES, pageable)
                    : invitationRepository.findByBookingIdAndOrganisationIdAndStatus(bookingId, callerOrgId, status, pageable);
        } else {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            results = status == null
                    ? invitationRepository.findByBookingIdAndOrganisationIdAndFacilityIdInAndStatusIn(
                            bookingId, callerOrgId, allowedFacilities, InvitationStatus.VISIBLE_STATUSES, pageable)
                    : invitationRepository.findByBookingIdAndOrganisationIdAndFacilityIdInAndStatus(
                            bookingId, callerOrgId, allowedFacilities, status, pageable);
        }

        return toPageResponse(results, principal);
    }

    private Instant resolveAndValidateExpiresAt(Instant now, Instant shiftStartTime, Instant requestedExpiresAt) {
        Instant minExpiry = now.plus(MIN_EXPIRY_LEAD);
        Instant maxWindow = now.plus(MAX_EXPIRY_WINDOW);
        Instant maxExpiry = maxWindow.isBefore(shiftStartTime) ? maxWindow : shiftStartTime;

        if (requestedExpiresAt == null) {
            Instant defaultExpiry = now.plus(Duration.ofHours(defaultExpiryHours));
            return defaultExpiry.isAfter(maxExpiry) ? maxExpiry : defaultExpiry;
        }
        if (requestedExpiresAt.isBefore(minExpiry) || requestedExpiresAt.isAfter(maxExpiry)) {
            throw new DomainValidationException(
                    "expiresAt must be between 15 minutes from now and the earlier of 7 days from now or shift startTime");
        }
        return requestedExpiresAt;
    }

    private EligibilityEvaluation evaluateEligibility(
            CarerSummary carer,
            List<AvailabilityBlockSummary> blocks,
            BookingSummary booking) {
        CandidateCarer candidateCarer = new CandidateCarer(
                carer.id(),
                carer.organisationId(),
                carer.grade(),
                carer.qualifications(),
                carer.location(),
                carer.latitude(),
                carer.longitude(),
                WorkAuthorization.fromVisaStatus(carer.visaStatus()),
                carer.maxTravelDistance(),
                carer.status());

        String eligibilityShiftStatus = "HELD".equals(booking.status()) ? "OPEN" : booking.status();
        CandidateShift candidateShift = new CandidateShift(
                booking.id(),
                booking.organisationId(),
                booking.facilityId(),
                booking.grade(),
                booking.requiredQualifications(),
                booking.location(),
                booking.latitude(),
                booking.longitude(),
                booking.startTime(),
                booking.endTime(),
                eligibilityShiftStatus);

        CarerScheduleSummary schedule = blocks == null || blocks.isEmpty()
                ? CarerScheduleSummary.empty()
                : new CarerScheduleSummary(blocks.stream()
                        .map(b -> new ScheduledInterval(b.bookingId(), b.startTime(), b.endTime()))
                        .toList());

        return eligibilityEvaluator.evaluate(candidateCarer, schedule, candidateShift);
    }

    private static void requireCanRespondToInvitation(SanitasPrincipal principal, Invitation invitation) {
        UUID callerOrgId = principal.requireOrgId();
        UUID callerCarerId = principal.requireCarerId();
        if (!callerOrgId.equals(invitation.getOrganisationId())) {
            throw new DomainForbiddenException("Caller is not authorised for this invitation's organisation");
        }
        if (!callerCarerId.equals(invitation.getCarerId())) {
            throw new DomainForbiddenException("Carer caller can only respond to their own invitations");
        }
    }

    private static void requireCanViewInvitation(SanitasPrincipal principal, Invitation invitation) {
        UUID callerOrgId = principal.requireOrgId();
        if (!callerOrgId.equals(invitation.getOrganisationId())) {
            throw new DomainForbiddenException("Caller is not authorised for this invitation's organisation");
        }
        if (principal.isOrgAdmin()) {
            return;
        }
        if (principal.isFacilityManager()) {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            if (!allowedFacilities.contains(invitation.getFacilityId())) {
                throw new DomainForbiddenException("Caller is not authorised for this invitation's facility");
            }
            return;
        }
        if (principal.isCarer()) {
            UUID callerCarerId = principal.requireCarerId();
            if (!callerCarerId.equals(invitation.getCarerId())) {
                throw new DomainForbiddenException("Carer caller can only view their own invitations");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to view this invitation");
    }

    private static Pageable validatedPageable(int page, int size) {
        if (page < 0) {
            throw new DomainValidationException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainValidationException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        return PageRequest.of(page, size, DEFAULT_LIST_SORT);
    }

    private static PageResponse<InvitationResponse> toPageResponse(Page<Invitation> page, SanitasPrincipal principal) {
        List<InvitationResponse> content = page.getContent().stream()
                .map(inv -> InvitationResponse.from(inv, principal))
                .toList();
        return new PageResponse<>(
                content,
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isFirst(),
                page.isLast());
    }

    private static String normalizeOptionalText(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String buildCreateFingerprint(
            UUID orgId,
            UUID bookingId,
            UUID carerId,
            String message,
            Instant requestedExpiresAt,
            boolean declineWaiting) {
        // Keep the pre-upgrade canonical format when declineWaiting is false so retries of
        // pre-upgrade idempotency keys still match seamlessly.
        String canonical = orgId + "|" + bookingId + "|" + carerId + "|"
                + (message == null ? "" : message) + "|"
                + (requestedExpiresAt == null ? "" : requestedExpiresAt.toString())
                + (declineWaiting ? "|declineWaiting=true" : "");
        return OPERATION_CREATE + ":" + sha256Hex(canonical);
    }

    private static String buildRespondFingerprint(
            UUID orgId, UUID carerId, UUID invitationId, InvitationDecision decision, String reason) {
        String canonical = orgId + "|" + carerId + "|" + invitationId + "|" + decision.name() + "|"
                + (reason == null ? "" : reason);
        return OPERATION_RESPOND + ":" + sha256Hex(canonical);
    }

    private static String buildWithdrawFingerprint(UUID orgId, UUID invitationId, String reason) {
        String canonical = orgId + "|" + invitationId + "|" + (reason == null ? "" : reason);
        return OPERATION_WITHDRAW + ":" + sha256Hex(canonical);
    }

    public static String deriveOrchestratorAcceptKey(UUID invitationId, String normalizedIdempotencyKey) {
        if (normalizedIdempotencyKey != null) {
            return "inv-acc-" + sha256Hex(invitationId + ":" + normalizedIdempotencyKey).substring(0, 32);
        }
        return "inv-acc-" + UUID.randomUUID();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private enum LockCallOutcome {
        SUCCESS,
        REFUSED,
        UNREACHABLE
    }

    private record InvalidationResult(Invitation endedPending, Invitation abortedPreparing) {
        static InvalidationResult endedPending(Invitation invitation) {
            return new InvalidationResult(invitation, null);
        }

        static InvalidationResult aborted(Invitation invitation) {
            return new InvalidationResult(null, invitation);
        }
    }

    private record CreateIdempotencyHit(Invitation replayed, Invitation preparingToResume) {
        static CreateIdempotencyHit replayed(Invitation invitation) {
            return new CreateIdempotencyHit(invitation, null);
        }

        static CreateIdempotencyHit resume(Invitation preparing) {
            return new CreateIdempotencyHit(null, preparing);
        }
    }

    private record CreatePreparation(
            Invitation preparing,
            Invitation replayed,
            boolean resumed,
            List<Invitation> expired) {
        static CreatePreparation created(Invitation preparing, List<Invitation> expired) {
            return new CreatePreparation(preparing, null, false, expired);
        }

        static CreatePreparation resume(Invitation preparing) {
            return new CreatePreparation(preparing, null, true, List.of());
        }

        static CreatePreparation replayed(Invitation replayed) {
            return new CreatePreparation(null, replayed, false, List.of());
        }
    }

    private record PromoteResult(Invitation invitation, boolean alreadyPromoted, boolean aborted) {
        static PromoteResult promotedResult(Invitation invitation) {
            return new PromoteResult(invitation, false, false);
        }

        static PromoteResult alreadyPromotedResult(Invitation invitation) {
            return new PromoteResult(invitation, true, false);
        }

        static PromoteResult abortedResult() {
            return new PromoteResult(null, false, true);
        }
    }

    private record RespondPreparation(Invitation ready, Invitation replayed, Invitation expiredNow) {
        static RespondPreparation ready(Invitation invitation) {
            return new RespondPreparation(invitation, null, null);
        }

        static RespondPreparation replayed(Invitation invitation) {
            return new RespondPreparation(null, invitation, null);
        }

        static RespondPreparation expiredNow(Invitation invitation) {
            return new RespondPreparation(null, null, invitation);
        }
    }

    private record DeclineCommitResult(Invitation declined, Invitation replayed, Invitation expiredNow) {
        static DeclineCommitResult declined(Invitation invitation) {
            return new DeclineCommitResult(invitation, null, null);
        }

        static DeclineCommitResult replayed(Invitation invitation) {
            return new DeclineCommitResult(null, invitation, null);
        }

        static DeclineCommitResult expiredNow(Invitation invitation) {
            return new DeclineCommitResult(null, null, invitation);
        }
    }

    private record AcceptCommitResult(Invitation accepted, Invitation replayed, boolean alreadyAccepted) {
        static AcceptCommitResult accepted(Invitation accepted) {
            return new AcceptCommitResult(accepted, null, false);
        }

        static AcceptCommitResult alreadyAccepted(Invitation accepted) {
            return new AcceptCommitResult(accepted, null, true);
        }

        static AcceptCommitResult replayed(Invitation replayed) {
            return new AcceptCommitResult(null, replayed, false);
        }
    }

    private record WithdrawCommitResult(Invitation withdrawn, Invitation replayed, Invitation expiredNow) {
        static WithdrawCommitResult withdrawn(Invitation invitation) {
            return new WithdrawCommitResult(invitation, null, null);
        }

        static WithdrawCommitResult replayed(Invitation invitation) {
            return new WithdrawCommitResult(null, invitation, null);
        }

        static WithdrawCommitResult expiredNow(Invitation invitation) {
            return new WithdrawCommitResult(null, null, invitation);
        }
    }
}
