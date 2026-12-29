package com.healthcare.staffing.invitation.service;

import com.healthcare.staffing.invitation.client.BookingLookupClient;
import com.healthcare.staffing.invitation.client.CarerLookupClient;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.invitation.dto.BookingSummary;
import com.healthcare.staffing.invitation.dto.CarerSummary;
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
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.events.invitation.InvitationCreated;
import com.healthcare.staffing.shared.events.invitation.InvitationExpired;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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

    private static final Duration MIN_EXPIRY_LEAD = Duration.ofMinutes(15);
    private static final Duration MAX_EXPIRY_WINDOW = Duration.ofDays(7);
    private static final int MAX_PAGE_SIZE = 100;
    private static final String OPERATION_CREATE = "CREATE";
    private static final String EXPIRY_ACTOR = "SYSTEM:invitation-service";
    private static final String IDEMPOTENCY_CONFLICT_MESSAGE =
            "Idempotency-Key was already used with different request parameters";
    private static final Sort DEFAULT_LIST_SORT = Sort.by(
            Sort.Order.desc("createdAt"),
            Sort.Order.asc("id"));

    private static final Logger logger = LoggerFactory.getLogger(InvitationService.class);

    private final InvitationRepository invitationRepository;
    private final InvitationIdempotencyRecordRepository idempotencyRecordRepository;
    private final BookingLookupClient bookingLookupClient;
    private final CarerLookupClient carerLookupClient;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final HardEligibilityEvaluator eligibilityEvaluator;
    private final Clock clock;
    private final int maxPendingPerShift;
    private final int defaultExpiryHours;

    @Autowired
    public InvitationService(
            InvitationRepository invitationRepository,
            InvitationIdempotencyRecordRepository idempotencyRecordRepository,
            BookingLookupClient bookingLookupClient,
            CarerLookupClient carerLookupClient,
            KafkaTemplate<String, Object> kafkaTemplate,
            Clock clock,
            @Value("${sanitas.matching.platform-catchment-radius-miles:"
                    + HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES + "}")
            int platformCatchmentRadiusMiles,
            @Value("${sanitas.invitations.max-pending-per-shift:" + DEFAULT_MAX_PENDING_PER_SHIFT + "}")
            int maxPendingPerShift,
            @Value("${sanitas.invitations.default-expiry-hours:" + DEFAULT_EXPIRY_HOURS + "}")
            int defaultExpiryHours) {
        if (maxPendingPerShift <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.max-pending-per-shift must be positive");
        }
        if (defaultExpiryHours <= 0) {
            throw new IllegalArgumentException("sanitas.invitations.default-expiry-hours must be positive");
        }
        this.invitationRepository = invitationRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.bookingLookupClient = bookingLookupClient;
        this.carerLookupClient = carerLookupClient;
        this.kafkaTemplate = kafkaTemplate;
        this.clock = clock;
        this.eligibilityEvaluator = new HardEligibilityEvaluator(platformCatchmentRadiusMiles);
        this.maxPendingPerShift = maxPendingPerShift;
        this.defaultExpiryHours = defaultExpiryHours;
    }

    /**
     * Creates a targeted or standard shift invitation after authoritative D-17 hard eligibility,
     * shift timing, expiry bounds, and spam-cap validation (#37, #38, #43, PF-53, Q-05, Q-06).
     *
     * <p>Note: DB persistence and Kafka publication are not yet atomic (transactional outbox #1
     * is tracked in Milestone #22); {@code saveAndFlush} runs before {@code kafkaTemplate.send}.
     */
    @Transactional
    public Invitation createInvitation(
            SanitasPrincipal principal,
            UUID bookingId,
            UUID carerId,
            String rawMessage,
            Instant requestedExpiresAt,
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
        String fingerprint = buildCreateFingerprint(callerOrgId, bookingId, carerId, normalizedMessage, requestedExpiresAt);

        if (idempotencyKey != null) {
            Optional<InvitationIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (!existing.get().matches(OPERATION_CREATE, fingerprint)) {
                    throw new DomainConflictException(IDEMPOTENCY_CONFLICT_MESSAGE);
                }
                Invitation replayed = invitationRepository.findById(existing.get().getInvitationId())
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Invitation not found: " + existing.get().getInvitationId()));
                requireCanViewInvitation(principal, replayed);
                return replayed;
            }
        }

        // Load authoritative state from owning write services
        BookingSummary booking = bookingLookupClient.getBooking(bookingId);
        principal.requireCanManageFacility(booking.organisationId(), booking.facilityId());

        CarerSummary carer = carerLookupClient.getCarer(carerId);
        List<AvailabilityBlockSummary> blocks = carerLookupClient.getAvailabilityBlocks(carerId);

        if (!"OPEN".equals(booking.status())) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "Shift is not open for invitations");
        }

        Instant now = Instant.now(clock);
        Instant minStartThreshold = now.plus(MIN_EXPIRY_LEAD);
        if (!booking.startTime().isAfter(minStartThreshold)) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_ALREADY_STARTED,
                    "Cannot send an invitation within 15 minutes of shift start or after the shift has started");
        }

        Instant resolvedExpiresAt = resolveAndValidateExpiresAt(now, booking.startTime(), requestedExpiresAt);

        // Authoritative D-17 hard eligibility + hard availability evaluation; soft preferences allowed (PF-53)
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

        // No scheduled expiry job yet (#41), so overdue rows must stop counting here
        List<Invitation> expired = expireOverdueInvitations(bookingId, now);

        // Spam caps (Q-06): max 1 active PENDING per (bookingId, carerId) and max N active PENDING per shift
        if (invitationRepository.existsByBookingIdAndCarerIdAndStatus(bookingId, carerId, InvitationStatus.PENDING)) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.DUPLICATE_PENDING_INVITATION,
                    "A pending invitation already exists for this carer and shift");
        }
        if (invitationRepository.countByBookingIdAndStatus(bookingId, InvitationStatus.PENDING) >= maxPendingPerShift) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_INVITATION_LIMIT_REACHED,
                    "Maximum number of pending invitations reached for this shift");
        }

        List<String> softReasons = evaluation.softExclusionReasons().stream()
                .map(Enum::name)
                .toList();

        Invitation invitation = new Invitation(
                UUID.randomUUID(),
                booking.organisationId(),
                booking.facilityId(),
                bookingId,
                carerId,
                booking.hourlyRate(),
                normalizedMessage,
                softReasons,
                resolvedExpiresAt,
                actor,
                now);
        invitation.recordShiftSnapshot(booking.startTime(), booking.endTime(), booking.location());

        Invitation saved = invitationRepository.saveAndFlush(invitation);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(new InvitationIdempotencyRecord(
                    idempotencyKey, OPERATION_CREATE, saved.getId(), fingerprint, now));
        }

        // Published only now, so a rejected request cannot announce an expiry that was rolled back
        expired.forEach(overdue -> publishExpired(overdue, now));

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
            invitation.setUpdatedAt(now);
            invitation.setUpdatedBy(EXPIRY_ACTOR);
        });
        // Flush before inserting: the pending-invitation unique index must see the old rows as expired
        return invitationRepository.saveAllAndFlush(overdue);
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
                        EXPIRY_ACTOR));
    }

    @Transactional(readOnly = true)
    public Invitation getInvitation(SanitasPrincipal principal, UUID invitationId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Invitation invitation = invitationRepository.findById(invitationId)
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
        Pageable pageable = validatedPageable(page, size);
        UUID callerOrgId = principal.requireOrgId();

        Page<Invitation> results;
        if (principal.isOrgAdmin()) {
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationId(carerId, callerOrgId, pageable)
                    : invitationRepository.findByCarerIdAndOrganisationIdAndStatus(carerId, callerOrgId, status, pageable);
        } else if (principal.isFacilityManager()) {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationIdAndFacilityIdIn(
                            carerId, callerOrgId, allowedFacilities, pageable)
                    : invitationRepository.findByCarerIdAndOrganisationIdAndFacilityIdInAndStatus(
                            carerId, callerOrgId, allowedFacilities, status, pageable);
        } else if (principal.isCarer()) {
            UUID callerCarerId = principal.requireCarerId();
            if (!callerCarerId.equals(carerId)) {
                throw new DomainForbiddenException("Carer caller can only view their own invitations");
            }
            results = status == null
                    ? invitationRepository.findByCarerIdAndOrganisationId(carerId, callerOrgId, pageable)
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
                    ? invitationRepository.findByBookingIdAndOrganisationId(bookingId, callerOrgId, pageable)
                    : invitationRepository.findByBookingIdAndOrganisationIdAndStatus(bookingId, callerOrgId, status, pageable);
        } else {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            results = status == null
                    ? invitationRepository.findByBookingIdAndOrganisationIdAndFacilityIdIn(
                            bookingId, callerOrgId, allowedFacilities, pageable)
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
                booking.status());

        CarerScheduleSummary schedule = blocks == null || blocks.isEmpty()
                ? CarerScheduleSummary.empty()
                : new CarerScheduleSummary(blocks.stream()
                        .map(b -> new ScheduledInterval(b.bookingId(), b.startTime(), b.endTime()))
                        .toList());

        return eligibilityEvaluator.evaluate(candidateCarer, schedule, candidateShift);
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
            UUID orgId, UUID bookingId, UUID carerId, String message, Instant requestedExpiresAt) {
        String canonical = orgId + "|" + bookingId + "|" + carerId + "|"
                + (message == null ? "" : message) + "|"
                + (requestedExpiresAt == null ? "" : requestedExpiresAt.toString());
        return OPERATION_CREATE + ":" + sha256Hex(canonical);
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
}
