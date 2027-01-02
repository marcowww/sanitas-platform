package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.BookingClientException;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.BookingServiceException;
import com.healthcare.staffing.orchestration.client.BookingServiceClient.RetryableBookingServiceException;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient.CarerClientException;
import com.healthcare.staffing.orchestration.client.CarerServiceClient.CarerServiceException;
import com.healthcare.staffing.orchestration.client.CarerServiceClient.RetryableCarerServiceException;
import com.healthcare.staffing.orchestration.client.ShiftRequestClient;
import com.healthcare.staffing.orchestration.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.dto.CarerSummary;
import com.healthcare.staffing.orchestration.dto.ShiftRequestTicketSummary;
import com.healthcare.staffing.orchestration.dto.ShiftRequestView;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.orchestration.service.BookingOrchestrationService.OrchestrationException;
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
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Orchestrates carer shift-request flows across {@code booking-service} and {@code carer-service}
 * (#80 Step 4): take (HOLD / APPLY), withdraw, accept, decline, and scheduled repair of interrupted
 * reservations and pending block releases.
 */
@Service
public class ShiftRequestOrchestrationService {

    public static final int DEFAULT_REPAIR_BATCH_SIZE = 100;

    private static final String ENDING_WITHDRAWN = "WITHDRAWN";
    private static final String ENDING_DECLINED = "DECLINED";
    private static final String ENDING_NOT_ELIGIBLE = "NOT_ELIGIBLE";
    private static final String ENDING_NOT_AVAILABLE = "NOT_AVAILABLE";

    private static final Logger logger = LoggerFactory.getLogger(ShiftRequestOrchestrationService.class);

    private final ShiftRequestClient shiftRequestClient;
    private final BookingServiceClient bookingServiceClient;
    private final CarerServiceClient carerServiceClient;
    private final HardEligibilityEvaluator eligibilityEvaluator;
    private final Clock clock;
    private final int repairBatchSize;

    @Autowired
    public ShiftRequestOrchestrationService(
            ShiftRequestClient shiftRequestClient,
            BookingServiceClient bookingServiceClient,
            CarerServiceClient carerServiceClient,
            Clock clock,
            @Value("${sanitas.matching.platform-catchment-radius-miles:"
                    + HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES + "}")
            int platformCatchmentRadiusMiles,
            @Value("${sanitas.shift-requests.repair-batch-size:" + DEFAULT_REPAIR_BATCH_SIZE + "}")
            int repairBatchSize) {
        if (repairBatchSize <= 0) {
            throw new IllegalArgumentException("sanitas.shift-requests.repair-batch-size must be positive");
        }
        this.shiftRequestClient = shiftRequestClient;
        this.bookingServiceClient = bookingServiceClient;
        this.carerServiceClient = carerServiceClient;
        this.eligibilityEvaluator = new HardEligibilityEvaluator(platformCatchmentRadiusMiles);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.repairBatchSize = repairBatchSize;
    }

    /**
     * Carer takes or applies for an open shift (#80):
     * <ol>
     *   <li>Authoritative eligibility & overlap preflight against owning services.</li>
     *   <li>{@code POST /api/shift-requests} creates (or resumes) the request in {@code booking-service}.</li>
     *   <li>For {@code HOLD} while {@code RESERVING}: blocks carer time with {@code X-Assignment-Token},
     *       closing the request if definitively refused by {@code carer-service}.</li>
     *   <li>For {@code HOLD}: calls {@code POST /api/shift-requests/{id}/reserve}, removing the block by
     *       token if the request ended meanwhile.</li>
     * </ol>
     */
    public ShiftRequestView takeShift(
            SanitasPrincipal principal,
            UUID bookingId,
            UUID requestedCarerId,
            long termsVersion,
            String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(bookingId, "bookingId must not be null");

        UUID carerId = principal.requireCarerId();
        if (!principal.isCarer()) {
            throw new DomainForbiddenException("Only a carer can take or apply for a shift");
        }
        if (requestedCarerId != null && !requestedCarerId.equals(carerId)) {
            throw new DomainForbiddenException("Carer can only request shifts for themselves");
        }
        principal.requireOrgId();

        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);

        // Preflight 1: load carer profile & booking via reconciler (so HELD/BOOKED/CANCELLED yields 409, not 403)
        CarerSummary carer = loadCarerOrThrow(carerId, bookingId);
        BookingSummary booking = loadBookingForCarer(principal, bookingId, carerId);

        // Reject if caller saw newer terms than the booking snapshot we are checking; let booking-service decide older versions
        if (termsVersion > booking.effectiveTermsVersion()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_TERMS_CHANGED,
                    "This shift changed while you were looking at it; refresh and try again");
        }

        if ("OPEN".equals(booking.status()) || "HELD".equals(booking.status())) {
            List<AvailabilityBlockSummary> blocks = loadAvailabilityBlocksOrThrow(carerId, bookingId);
            // Ignore any unreleased block for THIS same booking so booking-service can return TRY_AGAIN_SHORTLY,
            // and treat HELD as open because an expired hold still shows HELD until booking-service locks the shift.
            enforceHardEligibility(carer, blocksExcludingBooking(blocks, bookingId), booking, true);
        } else if (idempotencyKey == null) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "This shift is no longer open");
        }

        // Step 2: create (or resume / replay) the request in booking-service
        ShiftRequestTicketSummary ticket;
        try {
            ticket = shiftRequestClient.createRequest(bookingId, carerId, termsVersion, idempotencyKey);
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Failed to create shift request", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        // APPLY, already-ended replays, CHOSEN, or already-RESERVED holds need no further step
        if (!ticket.isHold() || !ticket.isWaiting() || !ticket.isReserving()) {
            return loadShiftRequestViewOrFallback(ticket);
        }

        // Step 3 (HOLD while RESERVING): block carer time with attempt token

        String blockKey = blockKey(ticket.id(), ticket.attempt());
        String blockToken = ticket.assignmentToken();
        try {
            carerServiceClient.blockAvailability(
                    carerId, bookingId, ticket.startTime(), ticket.endTime(), blockKey, blockToken);
        } catch (CarerClientException e) {
            String definiteEnding = definiteEndingForCarerRefusal(e);
            if (definiteEnding != null) {
                endRequestBestEffort(ticket.id(), definiteEnding, ticket.attempt());
            }
            throw mapCarerBlockClientException(e);
        } catch (RetryableCarerServiceException e) {
            // Uncertain outcome: block may have committed at timeout; do NOT close request (retry or repair job recovers)
            logger.error("Uncertain carer-service failure while blocking time for requestId={} bookingId={}",
                    ticket.id(), bookingId);
            throw new OrchestrationException(
                    "Holding the shift failed with an unknown outcome. Retry with the same Idempotency-Key or check shift status.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (CarerServiceException e) {
            // Circuit breaker open (pre-dispatch) — leave RESERVING for retry or repair job
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        // Step 4 (HOLD): mark time RESERVED in booking-service
        ShiftRequestTicketSummary reserved;
        try {
            reserved = shiftRequestClient.reserveRequest(ticket.id(), ticket.attempt());
        } catch (BookingClientException e) {
            // Never remove our block without confirming the request actually ended (a late reserve may already be ACCEPTED)
            return handleRefusedStepWithBlock(carerId, bookingId, ticket.id(), ticket.attempt(), blockToken, e, true);
        } catch (RetryableBookingServiceException e) {
            // Do NOT remove block: reserve may have committed or shift row was busy
            throw mapRetryableBookingException("Confirming the held shift failed", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        return loadShiftRequestViewOrFallback(reserved);
    }

    /**
     * Carer withdraws their shift request, then releases their reserved block immediately if ready
     * (best-effort; the repair job retries if release fails) (#80).
     */
    public ShiftRequestView withdrawShiftRequest(SanitasPrincipal principal, UUID requestId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(requestId, "requestId must not be null");
        if (!principal.isCarer()) {
            throw new DomainForbiddenException("Only the carer can withdraw their shift request");
        }
        principal.requireCarerId();
        principal.requireOrgId();

        ShiftRequestTicketSummary ticket;
        try {
            ticket = shiftRequestClient.endRequest(requestId, ENDING_WITHDRAWN, null, null);
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Failed to withdraw shift request", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        releaseImmediatelyIfReady(ticket, false);
        return loadShiftRequestViewOrFallback(ticket);
    }

    /**
     * Manager or org admin declines a shift request (with optional free-text reason, never logged),
     * then releases any reserved block immediately if ready (best-effort; repair job retries) (#80).
     */
    public ShiftRequestView declineShiftRequest(SanitasPrincipal principal, UUID requestId, String rawReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(requestId, "requestId must not be null");
        requireManager(principal);

        String normalizedReason = rawReason == null || rawReason.isBlank() ? null : rawReason.trim();
        ShiftRequestTicketSummary ticket;
        try {
            ticket = shiftRequestClient.endRequest(requestId, ENDING_DECLINED, null, normalizedReason);
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Failed to decline shift request", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        releaseImmediatelyIfReady(ticket, false);
        return loadShiftRequestViewOrFallback(ticket);
    }

    /**
     * Manager or org admin accepts a shift request (#80):
     * <ul>
     *   <li>{@code HOLD}: re-checks eligibility against owning services (closing as {@code NOT_ELIGIBLE}
     *       and releasing time only on a definite ineligibility answer), then confirms in one transaction.</li>
     *   <li>{@code APPLY}: chooses the applicant, re-checks eligibility, blocks carer time with
     *       {@code X-Assignment-Token}, then confirms booking (closing competing requests). On definite
     *       refusal, closes only this applicant and reopens the shift so other applicants keep waiting.</li>
     * </ul>
     */
    public ShiftRequestView acceptShiftRequest(SanitasPrincipal principal, UUID requestId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(requestId, "requestId must not be null");
        requireManager(principal);

        ShiftRequestView view;
        try {
            view = shiftRequestClient.getShiftRequest(requestId);
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Failed to load shift request", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        if ("ACCEPTED".equals(view.state())) {
            return view;
        }
        if ("EXPIRED".equals(view.state())) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.REQUEST_EXPIRED, "This request has expired");
        }
        if (!"WAITING".equals(view.state()) && !"CHOSEN".equals(view.state())) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.REQUEST_NOT_WAITING, "This request is no longer waiting for an answer");
        }

        if ("HOLD".equals(view.way())) {
            return acceptHeldShift(view);
        }
        return acceptApplicant(view);
    }

    private ShiftRequestView acceptHeldShift(ShiftRequestView view) {
        if (view.beingReserved()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                    "This carer's time is still being reserved; try again shortly");
        }

        // Re-check eligibility against owning services. Unreachable services fail without closing the request.
        CarerSummary carer = loadCarerForAcceptOrNullIfMissing(view.carerId());
        BookingSummary booking = loadBookingForManagerOrThrow(view.bookingId());

        if (isDefinitelyIneligible(carer, booking)) {
            ShiftRequestTicketSummary closed = endRequestOrThrow(view.id(), ENDING_NOT_ELIGIBLE, view.attempt());
            releaseImmediatelyIfReady(closed, false);
            logger.info("Closed held shift requestId={} as NOT_ELIGIBLE during manager accept", view.id());
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                    "Carer is no longer eligible for this shift; request has been closed");
        }

        ShiftRequestTicketSummary confirmed;
        try {
            confirmed = shiftRequestClient.confirmRequest(view.id(), view.attempt());
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Confirming the held shift failed", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
        return loadShiftRequestViewOrFallback(confirmed);
    }

    private ShiftRequestView acceptApplicant(ShiftRequestView view) {
        // Step 1: check carer & shift BEFORE choose so an unreachable service leaves the shift OPEN
        CarerSummary carer = loadCarerForAcceptOrNullIfMissing(view.carerId());
        BookingSummary booking = loadBookingForManagerOrThrow(view.bookingId());
        boolean definitelyIneligible = isDefinitelyIneligible(carer, booking);

        // Step 2: choose applicant (WAITING -> CHOSEN, shift -> HELD, timeState -> RESERVING, attempt++)
        ShiftRequestTicketSummary chosen;
        try {
            chosen = shiftRequestClient.chooseRequest(view.id());
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Choosing applicant failed", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        if (chosen.isAccepted()) {
            return loadShiftRequestViewOrFallback(chosen);
        }

        // Step 3: if definitely ineligible, close only this applicant (after choose) and fail honestly if /end fails
        if (definitelyIneligible) {
            endRequestOrThrow(chosen.id(), ENDING_NOT_ELIGIBLE, chosen.attempt());
            logger.info("Closed chosen applicant requestId={} as NOT_ELIGIBLE during manager accept", chosen.id());
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                    "Carer is no longer eligible for this shift; request has been closed");
        }

        // Step 4: block carer's time with attempt token
        String blockKey = blockKey(chosen.id(), chosen.attempt());
        String blockToken = chosen.assignmentToken();
        try {
            carerServiceClient.blockAvailability(
                    chosen.carerId(), chosen.bookingId(), chosen.startTime(), chosen.endTime(), blockKey, blockToken);
        } catch (CarerClientException e) {
            String definiteEnding = definiteEndingForCarerRefusal(e);
            if (definiteEnding != null) {
                endRequestBestEffort(chosen.id(), definiteEnding, chosen.attempt());
            }
            throw mapCarerBlockClientException(e);
        } catch (RetryableCarerServiceException e) {
            // Uncertain outcome: do NOT close applicant; retry or repair job returns them to WAITING & cleans up
            logger.error("Uncertain carer-service failure while blocking chosen applicant requestId={} bookingId={}",
                    chosen.id(), chosen.bookingId());
            throw new OrchestrationException(
                    "Accepting the applicant failed with an unknown outcome. Please retry or check shift status.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (CarerServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        // Step 5: confirm booking in booking-service (books carer & closes competing applicants)
        ShiftRequestTicketSummary confirmed;
        try {
            confirmed = shiftRequestClient.confirmRequest(chosen.id(), chosen.attempt());
        } catch (BookingClientException e) {
            return handleRefusedStepWithBlock(
                    chosen.carerId(), chosen.bookingId(), chosen.id(), chosen.attempt(), blockToken, e, false);
        } catch (RetryableBookingServiceException e) {
            // Do NOT remove block: confirm may have committed or shift row was busy
            throw mapRetryableBookingException("Confirming the chosen applicant failed", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        return loadShiftRequestViewOrFallback(confirmed);
    }

    /**
     * Scheduled repair cycle (#80 Section 5):
     * <ol>
     *   <li>Lists unfinished requests via M2M {@code internal:reconcile}.</li>
     *   <li>For stuck {@code RESERVING}: calls {@code /repair} FIRST so a slow call cannot book without a block,
     *       then releases the attempt's block by token and marks it {@code RELEASED}.</li>
     *   <li>For ready {@code RELEASING}: releases the attempt's block by token and marks it {@code RELEASED}.</li>
     * </ol>
     * Never calls shift-wide {@code releaseBookingBlocks}; stops early if a downstream service is unreachable.
     */
    public int runRepairCycle() {
        PageResponse<ShiftRequestTicketSummary> unfinished;
        try {
            unfinished = shiftRequestClient.getUnfinished(0, repairBatchSize);
        } catch (RuntimeException e) {
            logger.warn("Shift-request repair cycle could not list unfinished requests; exception type: {}",
                    e.getClass().getSimpleName());
            return 0;
        }
        if (unfinished == null || unfinished.content() == null || unfinished.content().isEmpty()) {
            return 0;
        }

        Instant now = Instant.now(clock);
        int processedCount = 0;
        for (ShiftRequestTicketSummary ticket : unfinished.content()) {
            try {
                ShiftRequestTicketSummary current = ticket;
                if (current.isReserving()) {
                    // Always move out of RESERVING in booking-service BEFORE touching carer-service
                    current = shiftRequestClient.repairRequest(current.id(), current.attempt());
                }
                if (current.isReleasing()
                        && current.assignmentToken() != null
                        && canReleaseAt(current, now)) {
                    unblockByTokenAllowingNotFound(
                            current.carerId(), current.bookingId(), current.id(), current.attempt(),
                            current.assignmentToken(), true);
                    markReleasedInRepair(current.id(), current.attempt());
                    processedCount++;
                } else if (ticket.isReserving() && !current.isReserving()) {
                    processedCount++;
                }
            } catch (RetryableBookingServiceException
                     | RetryableCarerServiceException
                     | ServiceTokenAcquisitionException unreachable) {
                logger.warn("Stopping shift-request repair cycle early because a downstream dependency is unreachable ({})",
                        unreachable.getClass().getSimpleName());
                break;
            } catch (RuntimeException e) {
                logger.warn("Could not repair shift requestId={}; will retry next tick (exception type: {})",
                        ticket.id(), e.getClass().getSimpleName());
            }
        }
        return processedCount;
    }

    private void markReleasedInRepair(UUID requestId, int attempt) {
        try {
            shiftRequestClient.reconcileMarkReleased(requestId, attempt);
        } catch (BookingClientException e) {
            if (e.getStatusCode() == HttpStatus.CONFLICT.value()
                    && ConflictReasonCodes.TRY_AGAIN_SHORTLY.equals(e.getReasonCode())) {
                logger.info("Release window not yet open for requestId={} attempt={}; repair job will retry",
                        requestId, attempt);
                return;
            }
            throw e;
        }
    }

    private void releaseImmediatelyIfReady(ShiftRequestTicketSummary ticket, boolean useReconciler) {
        if (ticket == null
                || !ticket.isReleasing()
                || ticket.blockMayStillArrive()
                || ticket.assignmentToken() == null) {
            return;
        }
        try {
            unblockByTokenAllowingNotFound(
                    ticket.carerId(), ticket.bookingId(), ticket.id(), ticket.attempt(),
                    ticket.assignmentToken(), useReconciler);
            if (useReconciler) {
                shiftRequestClient.reconcileMarkReleased(ticket.id(), ticket.attempt());
            } else {
                shiftRequestClient.markReleased(ticket.id(), ticket.attempt());
            }
        } catch (RuntimeException e) {
            // The request ending already committed; repair job will complete the release.
            logger.warn("Immediate block release did not complete for requestId={} (repair job will retry); exception type: {}",
                    ticket.id(), e.getClass().getSimpleName());
        }
    }

    private void releaseOwnBlockBestEffort(
            UUID carerId, UUID bookingId, UUID requestId, int attempt, String blockToken) {
        if (blockToken == null) {
            return;
        }
        try {
            unblockByTokenAllowingNotFound(carerId, bookingId, requestId, attempt, blockToken, true);
        } catch (RuntimeException e) {
            logger.warn("Best-effort tokenised unblock failed for requestId={} bookingId={} (repair job will retry); exception type: {}",
                    requestId, bookingId, e.getClass().getSimpleName());
        }
    }

    private void unblockByTokenAllowingNotFound(
            UUID carerId, UUID bookingId, UUID requestId, int attempt, String blockToken, boolean useReconciler) {
        String key = unblockKey(requestId, attempt);
        try {
            if (useReconciler) {
                carerServiceClient.reconcileUnblockAvailability(carerId, bookingId, key, blockToken);
            } else {
                carerServiceClient.unblockAvailability(carerId, bookingId, key, blockToken);
            }
        } catch (CarerClientException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
                logger.info("Availability block already absent for requestId={} bookingId={}", requestId, bookingId);
                return;
            }
            throw e;
        }
    }

    private ShiftRequestView handleRefusedStepWithBlock(
            UUID carerId,
            UUID bookingId,
            UUID requestId,
            int attempt,
            String blockToken,
            BookingClientException refusal,
            boolean acceptReservedWaiting) {
        ShiftRequestView current;
        try {
            current = shiftRequestClient.getShiftRequest(requestId);
        } catch (RuntimeException readFailure) {
            // Cannot confirm the request ended: keep the block (it may already be ACCEPTED); repair job cleans up ended requests.
            logger.warn("Step refused with HTTP {} (reasonCode={}) for requestId={} and state lookup failed ({}); keeping block",
                    refusal.getStatusCode(), refusal.getReasonCode(), requestId, readFailure.getClass().getSimpleName());
            throw new OrchestrationException(refusal.getMessage(), refusal.getStatusCode(), refusal.getReasonCode(), refusal);
        }

        if ("ACCEPTED".equals(current.state())
                || (acceptReservedWaiting && "WAITING".equals(current.state()) && !current.beingReserved())) {
            logger.info("Request requestId={} already succeeded (state={}); keeping tokenised block and returning current view",
                    requestId, current.state());
            return current;
        }
        if (isEndedState(current.state())) {
            logger.warn("Request requestId={} ended (state={}) after HTTP {}; releasing our tokenised block",
                    requestId, current.state(), refusal.getStatusCode());
            releaseOwnBlockBestEffort(carerId, bookingId, requestId, attempt, blockToken);
        } else {
            logger.warn("Request requestId={} is still active (state={}, beingReserved={}) after HTTP {}; keeping block",
                    requestId, current.state(), current.beingReserved(), refusal.getStatusCode());
        }
        throw new OrchestrationException(refusal.getMessage(), refusal.getStatusCode(), refusal.getReasonCode(), refusal);
    }

    private ShiftRequestTicketSummary endRequestOrThrow(UUID requestId, String ending, int attempt) {
        try {
            return shiftRequestClient.endRequest(requestId, ending, attempt, null);
        } catch (RetryableBookingServiceException e) {
            throw mapRetryableBookingException("Closing the shift request failed", e);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private ShiftRequestTicketSummary endRequestBestEffort(UUID requestId, String ending, int attempt) {
        try {
            return shiftRequestClient.endRequest(requestId, ending, attempt, null);
        } catch (RuntimeException e) {
            logger.warn("Could not record ending={} for requestId={} attempt={} (repair job will recover); exception type: {}",
                    ending, requestId, attempt, e.getClass().getSimpleName());
            return null;
        }
    }

    private ShiftRequestView loadShiftRequestViewOrFallback(ShiftRequestTicketSummary ticket) {
        try {
            return shiftRequestClient.getShiftRequest(ticket.id());
        } catch (RuntimeException e) {
            logger.warn("Returning fallback view for committed shift requestId={}; trailing read failed ({})",
                    ticket.id(), e.getClass().getSimpleName());
            return ShiftRequestView.fromTicketFallback(ticket);
        }
    }

    private CarerSummary loadCarerOrThrow(UUID carerId, UUID bookingId) {
        try {
            return carerServiceClient.getCarer(carerId);
        } catch (CarerServiceException e) {
            logger.warn("Carer preflight lookup failed for bookingId={} (HTTP {})", bookingId, e.getStatusCode());
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private CarerSummary loadCarerForAcceptOrNullIfMissing(UUID carerId) {
        try {
            return carerServiceClient.getCarer(carerId);
        } catch (CarerClientException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
                return null;
            }
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (CarerServiceException e) {
            // Unreachable carer-service: leave shift and request untouched so manager can retry
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private boolean isDefinitelyIneligible(CarerSummary carer, BookingSummary booking) {
        if (carer == null) {
            return true;
        }
        if (!"OPEN".equals(booking.status()) && !"HELD".equals(booking.status())) {
            return false;
        }
        return !evaluateEligibility(carer, List.of(), booking, true).hardEligible();
    }

    private List<AvailabilityBlockSummary> loadAvailabilityBlocksOrThrow(UUID carerId, UUID bookingId) {
        try {
            return carerServiceClient.getAvailabilityBlocks(carerId);
        } catch (CarerServiceException e) {
            logger.warn("Carer availability lookup failed for bookingId={} (HTTP {})", bookingId, e.getStatusCode());
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private BookingSummary loadBookingForCarer(SanitasPrincipal principal, UUID bookingId, UUID carerId) {
        try {
            BookingSummary booking = bookingServiceClient.getBookingAsReconciler(bookingId);
            principal.requireCanOrchestrateBookingForCarer(booking.organisationId(), booking.facilityId(), carerId);
            return booking;
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private BookingSummary loadBookingForManagerOrThrow(UUID bookingId) {
        try {
            return bookingServiceClient.getBooking(bookingId);
        } catch (BookingServiceException e) {
            throw new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
    }

    private void enforceHardEligibility(
            CarerSummary carer,
            List<AvailabilityBlockSummary> blocks,
            BookingSummary booking,
            boolean treatHeldAsOpen) {
        EligibilityEvaluation eval = evaluateEligibility(carer, blocks, booking, treatHeldAsOpen);
        if (eval.canAssign()) {
            return;
        }
        if (eval.hardEligibilityReasons().contains(ExclusionReason.SHIFT_NOT_OPEN)) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "This shift is no longer open");
        }
        if (!eval.hardEligible()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                    "Carer does not satisfy hard eligibility requirements for this shift");
        }
        throw DomainConflictException.withReasonCode(
                ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                "Carer has overlapping availability blocks during this shift");
    }

    private EligibilityEvaluation evaluateEligibility(
            CarerSummary carer,
            List<AvailabilityBlockSummary> blocks,
            BookingSummary booking,
            boolean treatHeldAsOpen) {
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

        String effectiveStatus = treatHeldAsOpen && "HELD".equals(booking.status()) ? "OPEN" : booking.status();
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
                effectiveStatus);

        CarerScheduleSummary schedule = blocks == null || blocks.isEmpty()
                ? CarerScheduleSummary.empty()
                : new CarerScheduleSummary(blocks.stream()
                        .map(b -> new ScheduledInterval(b.bookingId(), b.startTime(), b.endTime()))
                        .toList());

        return eligibilityEvaluator.evaluate(candidateCarer, schedule, candidateShift);
    }

    private static List<AvailabilityBlockSummary> blocksExcludingBooking(
            List<AvailabilityBlockSummary> blocks, UUID bookingId) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        return blocks.stream()
                .filter(b -> !bookingId.equals(b.bookingId()))
                .toList();
    }

    /**
     * Maps definite {@code carer-service} block refusals to a {@code booking-service} ending.
     * Returns {@code null} for ambiguous 409 conflicts (such as a {@code carer-service} row-lock timeout
     * with no reasonCode) so we never falsely close a request as {@code NOT_AVAILABLE}.
     */
    private static String definiteEndingForCarerRefusal(CarerClientException e) {
        if (ConflictReasonCodes.CARER_NOT_ELIGIBLE.equals(e.getReasonCode())
                || e.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
            return ENDING_NOT_ELIGIBLE;
        }
        if (ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP.equals(e.getReasonCode())) {
            return ENDING_NOT_AVAILABLE;
        }
        return null;
    }

    private static OrchestrationException mapCarerBlockClientException(CarerClientException e) {
        if (e.getStatusCode() == HttpStatus.CONFLICT.value()
                && (e.getReasonCode() == null || e.getReasonCode().isBlank())) {
            return new OrchestrationException(
                    "Carer availability is busy; try again shortly",
                    HttpStatus.SERVICE_UNAVAILABLE.value(),
                    ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                    e);
        }
        return new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
    }

    private static boolean isEndedState(String state) {
        return "WITHDRAWN".equals(state)
                || "DECLINED".equals(state)
                || "EXPIRED".equals(state)
                || "CLOSED".equals(state);
    }

    /**
     * Passes {@code 503 TRY_AGAIN_SHORTLY} (row-lock timeout: this call wrote nothing) straight through
     * so the caller knows to retry with the same key; turns other retryable 5xx/timeout errors into
     * {@code 500 outcome=UNKNOWN}.
     */
    private static OrchestrationException mapRetryableBookingException(
            String context, RetryableBookingServiceException e) {
        if (ConflictReasonCodes.TRY_AGAIN_SHORTLY.equals(e.getReasonCode())) {
            return new OrchestrationException(e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }
        return new OrchestrationException(
                context + " with an unknown outcome. Please retry with the same Idempotency-Key or check shift status.",
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                true,
                e);
    }

    private static boolean canReleaseAt(ShiftRequestTicketSummary ticket, Instant now) {
        if (!ticket.blockMayStillArrive()) {
            return true;
        }
        return ticket.releaseNotBefore() == null || !ticket.releaseNotBefore().isAfter(now);
    }

    private static void requireManager(SanitasPrincipal principal) {
        if (!principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only organisation administrators or facility managers can perform this action");
        }
        principal.requireOrgId();
        if (principal.isFacilityManager() && !principal.isOrgAdmin()) {
            principal.requireFacilityIds();
        }
    }

    static String blockKey(UUID requestId, int attempt) {
        return "sr-blk-" + requestId + "-" + attempt;
    }

    static String unblockKey(UUID requestId, int attempt) {
        return "sr-unblk-" + requestId + "-" + attempt;
    }
}
