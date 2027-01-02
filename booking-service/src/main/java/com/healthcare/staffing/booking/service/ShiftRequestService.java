package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.domain.ShiftRequest.CloseReason;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftRequest.TimeState;
import com.healthcare.staffing.booking.domain.ShiftRequest.Way;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.EffectiveShiftSettings;
import com.healthcare.staffing.booking.dto.ShiftRequestOptions;
import com.healthcare.staffing.booking.dto.ShiftRequestResponse;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestCarerRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import com.healthcare.staffing.booking.service.ShiftGate.LockedShift;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import jakarta.persistence.criteria.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Carers taking shifts (#80). The orchestrator runs each flow: it checks that the carer is eligible,
 * blocks their time in carer-service and reports back here. This service decides who gets the shift.
 *
 * <p>Every command can be repeated: the same call gives the same answer, or continues where an
 * interrupted one stopped.</p>
 */
@Service
@Transactional
public class ShiftRequestService {

    private static final Duration SHORT_NOTICE = Duration.ofHours(24);

    /** How a request can end, other than by being accepted or by time running out. */
    /** Names the keys of repeated calls that found a request already waiting. */
    private static final String EXTRA_KEY = "SHIFT_REQUEST";

    public enum Ending { WITHDRAWN, DECLINED, NOT_ELIGIBLE, NOT_AVAILABLE }

    private final ShiftGate gate;
    private final BookingRepository bookings;
    private final ShiftRequestRepository requests;
    private final ShiftRequestCarerRepository carers;
    private final BookingIdempotencyRecordRepository extraKeys;
    private final ShiftSettingsService settings;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final boolean enabled;

    public ShiftRequestService(ShiftGate gate,
                               BookingRepository bookings,
                               ShiftRequestRepository requests,
                               ShiftRequestCarerRepository carers,
                               BookingIdempotencyRecordRepository extraKeys,
                               ShiftSettingsService settings,
                               KafkaTemplate<String, Object> kafkaTemplate,
                               @Value("${sanitas.shift-requests.enabled:false}") boolean enabled) {
        this.gate = gate;
        this.bookings = bookings;
        this.requests = requests;
        this.carers = carers;
        this.extraKeys = extraKeys;
        this.settings = settings;
        this.kafkaTemplate = kafkaTemplate;
        this.enabled = enabled;
    }

    /**
     * Takes a shift. Asking again while the request is waiting returns that request, and restarts the
     * time a block may take to arrive, because the caller is about to try that block again.
     *
     * @param termsVersion the shift's terms the carer saw, which the orchestrator checked as well
     */
    public ShiftRequestTicket create(
            SanitasPrincipal principal, UUID bookingId, UUID carerId, long termsVersion, String rawIdempotencyKey) {
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        requireIsCarer(principal, carerId);

        carers.insertIfMissing(carerId);
        carers.lock(carerId);
        LockedShift shift = gate.lock(bookingId);
        Booking booking = shift.booking();
        requireSameOrganisation(principal, booking.getOrganisationId());

        if (idempotencyKey != null) {
            ShiftRequest earlier = requests.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (earlier != null) {
                if (!earlier.getBookingId().equals(bookingId) || !earlier.getCarerId().equals(carerId)
                        || earlier.getTermsVersion() != termsVersion) {
                    throw keyUsedForSomethingElse();
                }
                return carryOn(shift, earlier);
            }
            BookingIdempotencyRecord extraKey = extraKeys.findById(idempotencyKey).orElse(null);
            if (extraKey != null) {
                return carryOn(shift, requestOf(extraKey, bookingId, carerId, termsVersion));
            }
        }

        ShiftRequest own = ownRequest(shift, carerId);
        if (own != null) {
            if (termsVersion != own.getTermsVersion() && termsVersion != booking.getTermsVersion()) {
                throw refused(ConflictReasonCodes.SHIFT_TERMS_CHANGED);
            }
            if (idempotencyKey != null) {
                // Remembered, so that a late repeat of this call can't take the shift again after a withdrawal
                extraKeys.saveAndFlush(new BookingIdempotencyRecord(
                        idempotencyKey, EXTRA_KEY, bookingId, carerId, extraKeyFor(own.getId(), termsVersion)));
            }
            return carryOn(shift, own);
        }

        EffectiveShiftSettings rules = settings.effective(booking.getOrganisationId(), booking.getFacilityId());
        String refusal = refusal(shift, carerId, termsVersion, rules);
        if (refusal != null) {
            throw refused(refusal);
        }

        Way way = way(shift, rules);
        ShiftRequest request = requests.save(new ShiftRequest(
                booking, carerId, way, deadline(booking, way, rules, shift.now()), idempotencyKey, shift.now()));
        shift.active().add(request);
        if (way == Way.HOLD) {
            booking.setStatus(Booking.BookingStatus.HELD);
            booking.setUpdatedBy(principal.auditActor());
        }
        gate.save(shift);
        return ShiftRequestTicket.from(request);
    }

    private ShiftRequest requestOf(BookingIdempotencyRecord extraKey, UUID bookingId, UUID carerId, long termsVersion) {
        return requests.findAllByBookingIdAndCarerId(bookingId, carerId).stream()
                .filter(request -> extraKey.matches(
                        EXTRA_KEY, bookingId, carerId, extraKeyFor(request.getId(), termsVersion)))
                .findFirst()
                .orElseThrow(ShiftRequestService::keyUsedForSomethingElse);
    }

    private static String extraKeyFor(UUID requestId, long termsVersion) {
        return requestId + "|" + termsVersion;
    }

    private static DomainConflictException keyUsedForSomethingElse() {
        return new DomainConflictException("Idempotency-Key was already used with different request parameters");
    }

    /** Leaves a chosen application alone: there the manager's side is blocking the time, not this caller. */
    private ShiftRequestTicket carryOn(LockedShift shift, ShiftRequest request) {
        if (request.getState() == State.WAITING && request.getTimeState() == TimeState.RESERVING) {
            request.reserveAgain(shift.now());
        }
        return ShiftRequestTicket.from(request);
    }

    /** The carer's time is blocked: from now on the shift is held, and a manager can accept. */
    public ShiftRequestTicket reserve(SanitasPrincipal principal, UUID requestId, int attempt) {
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        requireIsCarer(principal, request.getCarerId());
        requireSameOrganisation(principal, request.getOrganisationId());
        requireAttempt(request, attempt);
        if (request.getState() == State.ACCEPTED && request.getWay() == Way.HOLD) {
            return ShiftRequestTicket.from(request);
        }
        if (request.getState() != State.WAITING || request.getWay() != Way.HOLD) {
            throw ended(request);
        }
        if (request.getTimeState() == TimeState.RESERVING) {
            request.timeReserved();
            gate.save(shift);
        }
        return ShiftRequestTicket.from(request);
    }

    /**
     * Apply way: picks one of the waiting carers, so that their time can be blocked. The others keep
     * waiting until {@link #confirm}. Picking the same carer again continues the same attempt.
     */
    public ShiftRequestTicket choose(SanitasPrincipal principal, UUID requestId) {
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        requireManages(principal, request);
        if (request.getWay() != Way.APPLY) {
            throw new DomainValidationException("Only an application can be chosen; confirm a held shift instead");
        }
        switch (request.getState()) {
            case CHOSEN -> request.reserveAgain(shift.now());
            case WAITING -> {
                boolean timeIsFree = request.getTimeState() == TimeState.NONE
                        || request.getTimeState() == TimeState.RELEASED;
                if (shift.booking().getStatus() != Booking.BookingStatus.OPEN || !timeIsFree) {
                    throw refused(ConflictReasonCodes.TRY_AGAIN_SHORTLY);
                }
                request.choose(shift.now());
                shift.booking().setStatus(Booking.BookingStatus.HELD);
                shift.booking().setUpdatedBy(principal.auditActor());
                gate.save(shift);
            }
            case ACCEPTED -> { /* Repeated after it worked: the answer says so */ }
            default -> throw ended(request);
        }
        return ShiftRequestTicket.from(request);
    }

    /** Books the carer whose time is reserved, and closes the other requests. */
    public ShiftRequestTicket confirm(SanitasPrincipal principal, UUID requestId, int attempt) {
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        requireManages(principal, request);
        requireAttempt(request, attempt);
        if (request.getState() == State.ACCEPTED) {
            return ShiftRequestTicket.from(request);
        }
        if (!request.getState().isActive()) {
            throw ended(request);
        }
        boolean timeIsBlocked = request.getState() == State.CHOSEN || request.getTimeState() == TimeState.RESERVED;
        if (!timeIsBlocked) {
            throw refused(ConflictReasonCodes.TRY_AGAIN_SHORTLY);
        }

        Booking booking = shift.booking();
        String actor = principal.auditActor();
        request.accept(booking.getTermsVersion(), actor, shift.now());
        shift.active().remove(request);
        gate.end(shift, other -> true, other -> other.close(
                CloseReason.OTHER_CARER_CHOSEN, booking.getTermsVersion(), actor, shift.now()));
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(request.getCarerId());
        booking.setAssignmentToken(request.assignmentToken());
        booking.setBookedBy(actor);
        booking.setUpdatedBy(actor);
        Booking saved = gate.save(shift);

        kafkaTemplate.send(BookingService.BOOKING_EVENTS_TOPIC, saved.getId().toString(),
                new BookingBooked(saved.getId(), request.getCarerId(), saved.getVersion(), actor));
        return ShiftRequestTicket.from(request);
    }

    /**
     * Ends a request without booking anyone, and reopens the shift when it was held for this carer.
     *
     * @param attempt needed when the orchestrator ends it, so that an old call can't end a newer attempt
     * @param reason  only for a decline, only shown to the carer and the managers, never sent or logged
     */
    public ShiftRequestTicket end(
            SanitasPrincipal principal, UUID requestId, Ending ending, Integer attempt, String reason) {
        if (reason != null && ending != Ending.DECLINED) {
            throw new DomainValidationException("reason is only allowed when declining");
        }
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        boolean byOrchestrator = ending == Ending.NOT_ELIGIBLE || ending == Ending.NOT_AVAILABLE;
        // Checked again when a manager accepts a shift that the carer already holds
        boolean whileAcceptingHold = ending == Ending.NOT_ELIGIBLE
                && request.getWay() == Way.HOLD && isManager(principal);
        // Otherwise found out while blocking the time: on the carer's call for a hold, the manager's for a choice
        boolean whileBlocking = byOrchestrator && !whileAcceptingHold;
        boolean byCarer = ending == Ending.WITHDRAWN || (whileBlocking && request.getWay() == Way.HOLD);
        if (byCarer) {
            requireIsCarer(principal, request.getCarerId());
            requireSameOrganisation(principal, request.getOrganisationId());
        } else {
            requireManages(principal, request);
        }

        String actor = principal.auditActor();
        String declineReason = reason == null || reason.isBlank() ? null : reason.trim();
        if (isSameEnding(request, ending, actor, declineReason)) {
            return ShiftRequestTicket.from(request);
        }
        if (byOrchestrator) {
            if (attempt == null) {
                throw new DomainValidationException("attempt is required");
            }
            requireAttempt(request, attempt);
        }
        // Once an applicant is chosen, only the orchestrator can still undo that
        if (request.getState() != State.WAITING && !(byOrchestrator && request.getState() == State.CHOSEN)) {
            throw ended(request);
        }
        // Like confirm: the carer doesn't hold the shift yet, and a decline is final
        if ((ending == Ending.DECLINED || whileAcceptingHold) && request.getTimeState() == TimeState.RESERVING) {
            throw refused(ConflictReasonCodes.TRY_AGAIN_SHORTLY);
        }
        if (whileBlocking && request.getTimeState() != TimeState.RESERVING) {
            throw refused(ConflictReasonCodes.REQUEST_NOT_WAITING);
        }

        long terms = shift.booking().getTermsVersion();
        gate.end(shift, active -> active.getId().equals(requestId), active -> {
            switch (ending) {
                case WITHDRAWN -> active.withdraw(terms, actor, shift.now());
                case DECLINED -> active.decline(declineReason, false, terms, actor, shift.now());
                case NOT_ELIGIBLE -> active.close(CloseReason.NOT_ELIGIBLE, terms, actor, shift.now());
                case NOT_AVAILABLE -> active.close(CloseReason.NOT_AVAILABLE, terms, actor, shift.now());
            }
        });
        shift.booking().setUpdatedBy(actor);
        gate.save(shift);
        return ShiftRequestTicket.from(request);
    }

    private static boolean isSameEnding(ShiftRequest request, Ending ending, String actor, String declineReason) {
        return switch (ending) {
            case WITHDRAWN -> request.getState() == State.WITHDRAWN;
            case DECLINED -> request.getState() == State.DECLINED && actor.equals(request.getEndedBy())
                    && Objects.equals(declineReason, request.getDeclineReason());
            case NOT_ELIGIBLE -> request.getCloseReason() == CloseReason.NOT_ELIGIBLE;
            case NOT_AVAILABLE -> request.getCloseReason() == CloseReason.NOT_AVAILABLE;
        };
    }

    /** The block of this attempt is gone. Refused while that block could still arrive. */
    public ShiftRequestTicket released(SanitasPrincipal principal, UUID requestId, int attempt) {
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        if (!principal.isSystemReconciler()) {
            principal.requireCanOrchestrateBookingForCarer(
                    request.getOrganisationId(), request.getFacilityId(), request.getCarerId());
        }
        requireAttempt(request, attempt);
        if (request.getTimeState() == TimeState.RELEASING) {
            if (!request.canReleaseTime(shift.now())) {
                throw refused(ConflictReasonCodes.TRY_AGAIN_SHORTLY);
            }
            request.timeReleased();
        } else if (request.getTimeState() != TimeState.RELEASED) {
            throw new DomainConflictException("This request's time is not being released");
        }
        return ShiftRequestTicket.from(request);
    }

    /** Blocks to release and interrupted attempts to {@link #repair}, oldest first. */
    @Transactional(readOnly = true)
    public PageResponse<ShiftRequestTicket> unfinished(SanitasPrincipal principal, int page, int size) {
        requireReconciler(principal);
        PageResponse.validatePagination(page, size);
        Instant now = gate.now();
        return page(requests.findUnfinished(now, now.minus(ShiftRequest.BLOCK_MAY_ARRIVE), PageRequest.of(page, size)),
                ShiftRequestTicket::from);
    }

    /**
     * Undoes an attempt that was interrupted while the time was being blocked. This comes before the
     * block is released, so that a slow call that finishes later can't book a carer without one. Does
     * nothing when the attempt has moved on or was tried again meanwhile.
     */
    public ShiftRequestTicket repair(SanitasPrincipal principal, UUID requestId, int attempt) {
        requireReconciler(principal);
        LockedShift shift = lockShiftOf(requestId);
        ShiftRequest request = request(requestId);
        if (!request.getState().isActive() || request.getAttempt() != attempt
                || !request.isStuckReserving(shift.now())) {
            return ShiftRequestTicket.from(request);
        }
        String actor = principal.auditActor();
        long terms = shift.booking().getTermsVersion();
        if (request.getState() == State.CHOSEN) {
            request.waitAgain(shift.now());
            gate.end(shift, active -> active.isOverdue(shift.now()),
                    active -> active.expire(terms, actor, shift.now()));
            gate.reopenIfNobodyHolds(shift);
        } else {
            gate.end(shift, active -> active.getId().equals(requestId),
                    active -> active.close(CloseReason.INTERRUPTED, terms, actor, shift.now()));
        }
        gate.save(shift);
        return ShiftRequestTicket.from(request);
    }

    @Transactional(readOnly = true)
    public ShiftRequestOptions options(SanitasPrincipal principal, UUID bookingId) {
        UUID carerId = principal.requireCarerId();
        requireIsCarer(principal, carerId);
        Booking booking = bookings.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));
        requireSameOrganisation(principal, booking.getOrganisationId());

        Instant now = gate.now();
        List<ShiftRequest> active = new ArrayList<>(requests.findActive(bookingId));
        active.removeIf(request -> request.isOverdue(now));
        LockedShift shift = new LockedShift(booking, active, now);
        EffectiveShiftSettings rules = settings.effective(booking.getOrganisationId(), booking.getFacilityId());
        ShiftRequest own = ownRequest(shift, carerId);
        if (own != null) {
            return new ShiftRequestOptions(bookingId, false, null, own.getWay(), own.getDeadline(),
                    booking.getTermsVersion(), own.getId());
        }
        String refusal = refusal(shift, carerId, booking.getTermsVersion(), rules);
        if (refusal != null) {
            return new ShiftRequestOptions(
                    bookingId, false, refusal, null, null, booking.getTermsVersion(), null);
        }
        Way way = way(shift, rules);
        return new ShiftRequestOptions(bookingId, true, null, way, deadline(booking, way, rules, now),
                booking.getTermsVersion(), null);
    }

    @Transactional(readOnly = true)
    public ShiftRequestResponse get(SanitasPrincipal principal, UUID requestId) {
        ShiftRequest request = request(requestId);
        boolean manager = isManager(principal);
        if (manager) {
            principal.requireCanManageFacility(request.getOrganisationId(), request.getFacilityId());
        } else {
            requireIsCarer(principal, request.getCarerId());
            requireSameOrganisation(principal, request.getOrganisationId());
        }
        return ShiftRequestResponse.from(request, manager, gate.now());
    }

    /** A carer's own requests, or those of the care homes a manager looks after, newest first. */
    @Transactional(readOnly = true)
    public PageResponse<ShiftRequestResponse> list(
            SanitasPrincipal principal, UUID bookingId, UUID facilityId, State state, int page, int size) {
        PageResponse.validatePagination(page, size);
        boolean manager = isManager(principal);
        UUID organisationId = principal.requireOrgId();
        Set<UUID> facilityIds = manager && !principal.isOrgAdmin() ? principal.requireFacilityIds() : null;
        UUID carerId = manager ? null : principal.requireCarerId();
        if (carerId != null) {
            requireIsCarer(principal, carerId);
        }
        Instant now = gate.now();
        Specification<ShiftRequest> visible = (root, query, cb) -> {
            List<Predicate> all = new ArrayList<>();
            all.add(cb.equal(root.get("organisationId"), organisationId));
            if (facilityIds != null) {
                all.add(root.get("facilityId").in(facilityIds));
            }
            if (carerId != null) {
                all.add(cb.equal(root.get("carerId"), carerId));
            }
            if (bookingId != null) {
                all.add(cb.equal(root.get("bookingId"), bookingId));
            }
            if (facilityId != null) {
                all.add(cb.equal(root.get("facilityId"), facilityId));
            }
            if (state != null) {
                Predicate overdue = cb.and(cb.equal(root.get("state"), State.WAITING),
                        cb.lessThanOrEqualTo(root.get("deadline"), now));
                Predicate inState = cb.equal(root.get("state"), state);
                all.add(switch (state) {
                    case WAITING -> cb.and(inState, cb.not(overdue));
                    case EXPIRED -> cb.or(inState, overdue);
                    default -> inState;
                });
            }
            return cb.and(all.toArray(Predicate[]::new));
        };
        Sort newestFirst = Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by("id"));
        return page(requests.findAll(visible, PageRequest.of(page, size, newestFirst)),
                request -> ShiftRequestResponse.from(request, manager, now));
    }

    /** Why this carer can't take the shift now, or null when they can. */
    private String refusal(LockedShift shift, UUID carerId, long termsVersion, EffectiveShiftSettings rules) {
        Booking booking = shift.booking();
        Instant now = shift.now();
        if (!booking.isOpenOrHeld()) {
            return ConflictReasonCodes.SHIFT_NOT_OPEN;
        }
        if (!enabled || rules.way() == ShiftSettings.Way.OFF) {
            return ConflictReasonCodes.REQUESTS_OFF;
        }
        if (booking.getTermsVersion() != termsVersion) {
            return ConflictReasonCodes.SHIFT_TERMS_CHANGED;
        }
        // The same answer for a hold and an invitation: a carer isn't told that someone was invited.
        // Looks at the requests, because an overdue hold can still show as HELD when only reading.
        if (shift.active().stream().anyMatch(ShiftRequest::holdsShift) || gate.isInvitedTo(shift)) {
            return ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW;
        }
        if (now.isAfter(booking.getStartTime().minus(Duration.ofMinutes(rules.latestMinutesBeforeStart())))) {
            return ConflictReasonCodes.REQUEST_TOO_LATE;
        }
        if (requests.isDeclinedOnTheseTerms(booking.getId(), carerId, booking.getTermsVersion())) {
            return ConflictReasonCodes.REQUEST_DECLINED_BEFORE;
        }
        if (requests.isTimeNotReleased(booking.getId(), carerId)) {
            return ConflictReasonCodes.TRY_AGAIN_SHORTLY;
        }
        if (requests.countWaiting(carerId, now) >= rules.maxWaitingPerCarer()) {
            return ConflictReasonCodes.REQUEST_LIMIT_REACHED;
        }
        if (shift.active().size() >= rules.maxApplicantsPerShift()) {
            return ConflictReasonCodes.APPLICANT_LIMIT_REACHED;
        }
        return null;
    }

    /** A shift with waiting carers keeps the way they asked in, also after the home switches. */
    private static Way way(LockedShift shift, EffectiveShiftSettings rules) {
        if (!shift.active().isEmpty()) {
            return shift.active().getFirst().getWay();
        }
        return rules.way() == ShiftSettings.Way.HOLD ? Way.HOLD : Way.APPLY;
    }

    private static Instant deadline(Booking booking, Way way, EffectiveShiftSettings rules, Instant now) {
        boolean shortNotice = !booking.getStartTime().isAfter(now.plus(SHORT_NOTICE));
        int minutes = way == Way.APPLY ? rules.applicationMinutes()
                : shortNotice ? rules.shortNoticeHoldMinutes() : rules.holdMinutes();
        Instant deadline = now.plus(Duration.ofMinutes(minutes));
        return deadline.isBefore(booking.getStartTime()) ? deadline : booking.getStartTime();
    }

    private LockedShift lockShiftOf(UUID requestId) {
        return gate.lock(requests.findBookingId(requestId)
                .orElseThrow(() -> new ResourceNotFoundException("Shift request not found: " + requestId)));
    }

    private ShiftRequest request(UUID requestId) {
        return requests.findById(requestId)
                .orElseThrow(() -> new ResourceNotFoundException("Shift request not found: " + requestId));
    }

    private static ShiftRequest ownRequest(LockedShift shift, UUID carerId) {
        return shift.active().stream().filter(r -> r.getCarerId().equals(carerId)).findFirst().orElse(null);
    }

    private static void requireAttempt(ShiftRequest request, int attempt) {
        if (request.getAttempt() != attempt) {
            throw refused(ConflictReasonCodes.REQUEST_NOT_WAITING);
        }
    }

    private static boolean isManager(SanitasPrincipal principal) {
        return principal.isOrgAdmin() || principal.isFacilityManager();
    }

    private static void requireIsCarer(SanitasPrincipal principal, UUID carerId) {
        if (!principal.isCarer() || !principal.requireCarerId().equals(carerId)) {
            throw new DomainForbiddenException("Only the carer themselves can do this");
        }
    }

    private static void requireSameOrganisation(SanitasPrincipal principal, UUID organisationId) {
        if (!principal.requireOrgId().equals(organisationId)) {
            throw new DomainForbiddenException("Caller is not authorised for this booking's organisation");
        }
    }

    private static void requireManages(SanitasPrincipal principal, ShiftRequest request) {
        principal.requireCanManageFacility(request.getOrganisationId(), request.getFacilityId());
    }

    private static void requireReconciler(SanitasPrincipal principal) {
        if (!principal.isSystemReconciler()) {
            throw new DomainForbiddenException("Only the orchestrator's repair job can do this");
        }
    }

    private static DomainConflictException ended(ShiftRequest request) {
        return refused(request.getState() == State.EXPIRED
                ? ConflictReasonCodes.REQUEST_EXPIRED : ConflictReasonCodes.REQUEST_NOT_WAITING);
    }

    private static DomainConflictException refused(String reasonCode) {
        return DomainConflictException.withReasonCode(reasonCode, switch (reasonCode) {
            case ConflictReasonCodes.SHIFT_NOT_OPEN -> "This shift is no longer open";
            case ConflictReasonCodes.REQUESTS_OFF -> "This care home doesn't accept shift requests";
            case ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW -> "This shift is not available right now";
            case ConflictReasonCodes.REQUEST_TOO_LATE -> "It is too close to the start of this shift";
            case ConflictReasonCodes.REQUEST_DECLINED_BEFORE -> "This carer was declined for this shift";
            case ConflictReasonCodes.REQUEST_LIMIT_REACHED -> "This carer has reached their limit of waiting requests";
            case ConflictReasonCodes.APPLICANT_LIMIT_REACHED -> "This shift has reached its limit of applicants";
            case ConflictReasonCodes.SHIFT_TERMS_CHANGED -> "This shift has changed";
            case ConflictReasonCodes.REQUEST_EXPIRED -> "This request has expired";
            case ConflictReasonCodes.TRY_AGAIN_SHORTLY -> "An earlier change is still finishing; try again shortly";
            default -> "This request is no longer waiting for an answer";
        });
    }

    private static <S, T> PageResponse<T> page(Page<S> page, Function<S, T> map) {
        return new PageResponse<>(page.getContent().stream().map(map).toList(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages(), page.isFirst(), page.isLast());
    }
}
