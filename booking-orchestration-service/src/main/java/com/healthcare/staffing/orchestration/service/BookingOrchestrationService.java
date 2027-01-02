package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.dto.CarerSummary;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateCarer;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CandidateShift;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.CarerScheduleSummary;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.EligibilityEvaluation;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ExclusionReason;
import com.healthcare.staffing.shared.eligibility.HardEligibilityEvaluator.ScheduledInterval;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class BookingOrchestrationService {

    private static final Logger logger = LoggerFactory.getLogger(BookingOrchestrationService.class);

    private final BookingServiceClient bookingServiceClient;
    private final CarerServiceClient carerServiceClient;
    private final HardEligibilityEvaluator eligibilityEvaluator;

    public BookingOrchestrationService(
            BookingServiceClient bookingServiceClient,
            CarerServiceClient carerServiceClient) {
        this(bookingServiceClient, carerServiceClient, HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES);
    }

    @Autowired
    public BookingOrchestrationService(
            BookingServiceClient bookingServiceClient,
            CarerServiceClient carerServiceClient,
            @Value("${sanitas.matching.platform-catchment-radius-miles:"
                    + HardEligibilityEvaluator.DEFAULT_PLATFORM_CATCHMENT_RADIUS_MILES + "}")
            int platformCatchmentRadiusMiles) {
        this.bookingServiceClient = bookingServiceClient;
        this.carerServiceClient = carerServiceClient;
        this.eligibilityEvaluator = new HardEligibilityEvaluator(platformCatchmentRadiusMiles);
    }

    /**
     * Orchestrates the assignment of a carer to a booking.
     * Validates caller tenancy, carer self-scoping, and authoritative D-17 hard eligibility +
     * availability before mutating state (preventing spurious {@code BookingBooked} events or
     * false invitation superseding for ineligible carers), then books and blocks availability
     * with tokenized system-reconciler compensation on failure.
     */
    public void assignCarerToBooking(SanitasPrincipal principal, UUID bookingId, UUID carerId, String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        principal.auditActor();
        principal.requireCanInitiateCarerOperation(carerId);

        String rootKey = IdempotencyKeys.resolveOrGenerateRootKey(rawIdempotencyKey);
        String bookKey = IdempotencyKeys.derive(rootKey, ":book");
        String blockKey = IdempotencyKeys.derive(rootKey, ":block");
        String rollbackUnblockKey = IdempotencyKeys.derive(rootKey, ":rollback-unblock");
        String rollbackPulloutKey = IdempotencyKeys.derive(rootKey, ":rollback-pullout");

        logger.info("Starting carer assignment orchestration for bookingId={}", bookingId);

        // Preflight 1: load carer profile & verify tenancy BEFORE committing BOOKED
        CarerSummary carer;
        try {
            carer = carerServiceClient.getCarer(carerId);
        } catch (CarerServiceClient.CarerServiceException e) {
            logger.error("Carer preflight lookup failed for bookingId={} with HTTP status {}",
                    bookingId, e.getStatusCode());
            throw new OrchestrationException(
                    "Carer not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        // Preflight 2: load authoritative shift state & verify D-17 hard eligibility + booked overlaps
        BookingSummary preflightBooking;
        try {
            preflightBooking = loadBookingForAssignment(principal, bookingId, carerId);
        } catch (BookingServiceClient.BookingServiceException e) {
            logger.error("Booking preflight lookup failed for bookingId={} with HTTP status {}",
                    bookingId, e.getStatusCode());
            throw new OrchestrationException(
                    "Booking not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        boolean isPotentialIdempotentReplay = rawIdempotencyKey != null
                && "BOOKED".equals(preflightBooking.status())
                && carerId.equals(preflightBooking.assignedCarerId());

        if (!isPotentialIdempotentReplay) {
            List<AvailabilityBlockSummary> blocks;
            try {
                blocks = carerServiceClient.getAvailabilityBlocks(carerId);
            } catch (CarerServiceClient.CarerServiceException e) {
                logger.error("Carer availability preflight lookup failed for bookingId={} with HTTP status {}",
                        bookingId, e.getStatusCode());
                throw new OrchestrationException(
                        "Carer not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
            }
            enforceHardEligibility(carer, blocks, preflightBooking, false);
        }

        try {
            // Phase 1: Book the carer in the booking service (locks the shift into BOOKED)
            logger.info("Booking carer in booking service for bookingId={}", bookingId);
            bookingServiceClient.bookCarer(bookingId, carerId, bookKey);
        } catch (BookingServiceClient.RetryableBookingServiceException e) {
            // Phase 1 failed with an uncertain retryable error (5xx / timeout): a timed-out attempt
            // may have committed BOOKED, so attempt tokenized system-credential cleanup pullout.
            logger.error("Booking service failed with uncertain outcome for bookingId={}; attempting tokenized cleanup", bookingId);
            reconcilePossibleBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException(
                    "Booking not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Definite 4xx rejection or open circuit breaker (call never sent) - no rollback needed
            logger.error("Booking service rejected carer assignment for bookingId={}", bookingId);
            throw new OrchestrationException(
                    "Booking not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        try {
            // Phase 1b: Load authoritative shift times and verify the assignment is still owned by this carer
            BookingSummary booking = loadBookingForAssignment(principal, bookingId, carerId);
            if (!"BOOKED".equals(booking.status()) || !carerId.equals(booking.assignedCarerId())) {
                logger.warn("Booking {} changed state before availability blocking (status={}); skipping compensation",
                        bookingId, booking.status());
                throw new OrchestrationException(
                        "Booking assignment is no longer active for this carer",
                        HttpStatus.CONFLICT.value(),
                        ConflictReasonCodes.SHIFT_NOT_OPEN,
                        null);
            }

            // Re-verify hard eligibility against the now-locked booking in case an OPEN edit raced before /book.
            // Skipped on replay: the carer may have changed since a successful assignment, and undoing it here
            // would leave their availability block behind. A block that was never created is still refused
            // by carer-service below.
            if (!isPotentialIdempotentReplay) {
                try {
                    enforceHardEligibility(carer, List.of(), booking, true);
                } catch (DomainConflictException eligibilityRaceConflict) {
                    logger.warn("Locked booking {} failed post-book hard eligibility recheck; rolling back booking", bookingId);
                    rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
                    throw eligibilityRaceConflict;
                }
            }

            // Phase 2: Block carer availability using authoritative shift times and this booking's assignment token
            logger.info("Blocking carer availability for bookingId={}", bookingId);
            carerServiceClient.blockAvailability(
                    carerId, bookingId, booking.startTime(), booking.endTime(), blockKey, bookKey);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1b failed after Phase 1 succeeded - rollback phase 1 using reconciler credentials
            logger.error("Failed to load authoritative booking details for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException(
                    "Failed to load booking details: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (CarerServiceClient.RetryableCarerServiceException e) {
            // Phase 2 failed with an uncertain retryable error (5xx / timeout): carer-service may have
            // committed right at timeout, so reconcile any possible availability block by token before rolling back Phase 1.
            logger.error("Carer availability update failed with uncertain outcome for bookingId={}; reconciling block before booking rollback", bookingId);
            reconcilePossibleAvailabilityBlock(carerId, bookingId, rollbackUnblockKey, bookKey);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException(
                    "Carer not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (CarerServiceClient.CarerServiceException e) {
            // Definite 4xx rejection or open circuit breaker (call never sent) - no cleanup unblock needed
            logger.error("Carer availability update failed for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException(
                    "Carer not available: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (ServiceTokenAcquisitionException e) {
            // Token acquisition failed AFTER Phase 1 committed BOOKED; Phase 1b/2 was never sent,
            // so attempt booking rollback (which will surface 500 outcome=UNKNOWN if auth remains unavailable).
            logger.error("Service token acquisition failed after Phase 1 booked bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw e;
        }

        releaseBlockIfAssignmentEnded(principal, bookingId, carerId, rollbackUnblockKey, bookKey);
        logger.info("Successfully completed carer assignment orchestration for bookingId={}", bookingId);
    }

    /**
     * A cancellation or pullout can commit between the booking check and the availability block, and
     * would not see a block that did not exist yet. Re-read and release only this attempt's block by token.
     */
    private void releaseBlockIfAssignmentEnded(
            SanitasPrincipal principal, UUID bookingId, UUID carerId, String rollbackUnblockKey, String blockToken) {
        BookingSummary current;
        try {
            current = loadBookingForAssignment(principal, bookingId, carerId);
        } catch (BookingServiceClient.BookingServiceException | ServiceTokenAcquisitionException e) {
            // The assignment and its block are committed; only this safety re-read failed
            logger.warn("Could not re-check bookingId={} after blocking availability", bookingId);
            return;
        }
        boolean stillAssigned = carerId.equals(current.assignedCarerId())
                && ("BOOKED".equals(current.status()) || "COMPLETED".equals(current.status()));
        if (stillAssigned) {
            return;
        }
        logger.warn("Booking {} stopped being assigned while availability was blocked; releasing the block", bookingId);
        reconcilePossibleAvailabilityBlock(carerId, bookingId, rollbackUnblockKey, blockToken);
        throw new OrchestrationException(
                "Booking assignment is no longer active for this carer",
                HttpStatus.CONFLICT.value(),
                ConflictReasonCodes.SHIFT_NOT_OPEN,
                null);
    }

    /**
     * A carer's own token cannot read a shift that is cancelled or booked by someone else, which would
     * turn "shift not open" into a 403. Read with the service credential and check tenancy here.
     */
    private BookingSummary loadBookingForAssignment(SanitasPrincipal principal, UUID bookingId, UUID carerId) {
        if (principal.isOrgAdmin() || principal.isFacilityManager()) {
            return bookingServiceClient.getBooking(bookingId);
        }
        BookingSummary booking = bookingServiceClient.getBookingAsReconciler(bookingId);
        principal.requireCanOrchestrateBookingForCarer(booking.organisationId(), booking.facilityId(), carerId);
        return booking;
    }

    private void enforceHardEligibility(
            CarerSummary carer,
            List<AvailabilityBlockSummary> blocks,
            BookingSummary booking,
            boolean treatBookedAsOpen) {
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

        String effectiveStatus = treatBookedAsOpen && "BOOKED".equals(booking.status()) ? "OPEN" : booking.status();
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

        EligibilityEvaluation evaluation = eligibilityEvaluator.evaluate(candidateCarer, schedule, candidateShift);
        if (evaluation.canAssign()) {
            return;
        }
        if (evaluation.hardEligibilityReasons().contains(ExclusionReason.SHIFT_NOT_OPEN)) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "Booking is not available for assignment");
        }
        if (!evaluation.hardEligible()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                    "Carer does not satisfy hard eligibility requirements for this shift");
        }
        throw DomainConflictException.withReasonCode(
                ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                "Carer has overlapping availability blocks during this shift");
    }

    private void reconcilePossibleBookingAssignment(
            UUID bookingId, UUID carerId, String rollbackPulloutKey, String expectedAssignmentToken) {
        try {
            logger.info("Attempting tokenized cleanup pullout after uncertain Phase 1 failure for bookingId={}", bookingId);
            bookingServiceClient.reconcilePulloutCarer(
                    bookingId, carerId, "System rollback", rollbackPulloutKey, expectedAssignmentToken);
            logger.info("Tokenized cleanup pullout succeeded for bookingId={}", bookingId);
        } catch (BookingServiceClient.BookingClientException cleanupException) {
            int status = cleanupException.getStatusCode();
            boolean blockedByTimesheet = ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED
                    .equals(cleanupException.getReasonCode());
            if ((status == HttpStatus.CONFLICT.value() && !blockedByTimesheet)
                    || status == HttpStatus.NOT_FOUND.value()) {
                logger.info("Tokenized cleanup pullout found no active assignment under token for bookingId={} (HTTP {})",
                        bookingId, status);
                return;
            }
            logger.error("Critical: tokenized cleanup pullout failed for bookingId={} with HTTP status {}; manual intervention required",
                    bookingId, status);
            throw new OrchestrationException(
                    "Booking assignment outcome is unknown and cleanup failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    cleanupException);
        } catch (Exception cleanupException) {
            logger.error("Critical: tokenized cleanup pullout failed for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Booking assignment outcome is unknown and cleanup failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    cleanupException);
        }
    }

    private void reconcilePossibleAvailabilityBlock(
            UUID carerId, UUID bookingId, String rollbackUnblockKey, String blockToken) {
        try {
            logger.info("Attempting tokenized cleanup availability unblock after uncertain Phase 2 failure for bookingId={}", bookingId);
            carerServiceClient.reconcileUnblockAvailability(carerId, bookingId, rollbackUnblockKey, blockToken);
            logger.info("Cleanup availability unblock succeeded for bookingId={}", bookingId);
        } catch (CarerServiceClient.CarerClientException cleanupException) {
            if (cleanupException.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
                logger.info("Cleanup availability unblock confirmed no block exists for bookingId={}", bookingId);
                return;
            }
            logger.error("Critical: cleanup availability unblock failed for bookingId={} with HTTP status {}; manual intervention required",
                    bookingId, cleanupException.getStatusCode());
            throw new OrchestrationException(
                    "Carer availability block outcome is unknown and cleanup failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    cleanupException);
        } catch (Exception cleanupException) {
            logger.error("Critical: cleanup availability unblock failed for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Carer availability block outcome is unknown and cleanup failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    cleanupException);
        }
    }

    private void rollbackBookingAssignment(
            UUID bookingId, UUID carerId, String rollbackPulloutKey, String expectedAssignmentToken) {
        try {
            logger.info("Rolling back booking assignment for bookingId={}", bookingId);
            bookingServiceClient.reconcilePulloutCarer(
                    bookingId, carerId, "System rollback", rollbackPulloutKey, expectedAssignmentToken);
            logger.info("Successfully rolled back booking assignment for bookingId={}", bookingId);
        } catch (Exception rollbackException) {
            logger.error("Critical: booking rollback failed for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Carer assignment failed and rollback failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    rollbackException);
        }
    }

    /**
     * Orchestrates the removal of a carer from a booking.
     */
    public void removeCarerFromBooking(
            SanitasPrincipal principal, UUID bookingId, UUID carerId, String pulloutReason, String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        principal.auditActor();
        principal.requireCanInitiateCarerOperation(carerId);

        String rootKey = IdempotencyKeys.resolveOrGenerateRootKey(rawIdempotencyKey);
        String pulloutKey = IdempotencyKeys.derive(rootKey, ":pullout");
        String unblockKey = IdempotencyKeys.derive(rootKey, ":unblock");
        String rollbackBookKey = IdempotencyKeys.derive(rootKey, ":rollback-book");

        logger.info("Starting carer removal orchestration for bookingId={}", bookingId);

        try {
            // Phase 1: Remove carer from booking service
            logger.info("Removing carer from booking service for bookingId={}", bookingId);
            bookingServiceClient.pulloutCarer(bookingId, carerId, pulloutReason, pulloutKey, null);
        } catch (BookingServiceClient.RetryableBookingServiceException e) {
            logger.error("Critical: carer pullout failed with uncertain outcome for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Carer removal outcome is unknown after downstream failure. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (BookingServiceClient.BookingServiceException e) {
            logger.error("Booking service rejected carer removal for bookingId={}", bookingId);
            throw new OrchestrationException(
                    "Failed to remove carer from booking: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        try {
            // Phase 2: Unblock carer availability
            logger.info("Unblocking carer availability for bookingId={}", bookingId);
            carerServiceClient.unblockAvailability(carerId, bookingId, unblockKey);

            logger.info("Successfully completed carer removal orchestration for bookingId={}", bookingId);
        } catch (CarerServiceClient.CarerClientException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
                logger.warn("Availability block already absent during carer removal for bookingId={}; treating unblock as satisfied", bookingId);
                return;
            }
            logger.error("Carer availability unblock rejected for bookingId={} with HTTP status {}; initiating booking rollback",
                    bookingId, e.getStatusCode());
            rollbackCarerRemoval(bookingId, carerId, rollbackBookKey);
            throw new OrchestrationException(
                    "Failed to unblock carer availability: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (CarerServiceClient.RetryableCarerServiceException e) {
            logger.error("Critical: carer availability unblock failed with uncertain outcome for bookingId={}; skipping re-book", bookingId);
            throw new OrchestrationException(
                    "Carer availability unblock outcome is unknown; booking was pulled out without re-booking. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (CarerServiceClient.CarerServiceException e) {
            logger.error("Carer availability unblock failed for bookingId={}; initiating booking rollback", bookingId);
            rollbackCarerRemoval(bookingId, carerId, rollbackBookKey);
            throw new OrchestrationException(
                    "Failed to unblock carer availability: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        } catch (ServiceTokenAcquisitionException e) {
            logger.error("Service token acquisition failed after Phase 1 pullout for bookingId={}; initiating booking rollback", bookingId);
            rollbackCarerRemoval(bookingId, carerId, rollbackBookKey);
            throw e;
        }
    }

    /**
     * Orchestrates booking cancellation and releases any availability block held for the booking
     * in {@code carer-service} (part of #9). Safe to retry: an already cancelled booking skips
     * straight to the release, which is found by booking ID because cancellation clears the carer.
     *
     * @return the carer whose block was released, or {@code null} if no block was held
     */
    public UUID cancelBooking(
            SanitasPrincipal principal, UUID bookingId, String cancellationReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        principal.auditActor();

        logger.info("Starting booking cancellation orchestration for bookingId={}", bookingId);

        BookingSummary booking;
        try {
            booking = bookingServiceClient.getBooking(bookingId);
        } catch (BookingServiceClient.BookingServiceException e) {
            logger.error("Failed to load booking before cancellation for bookingId={} with HTTP status {}",
                    bookingId, e.getStatusCode());
            throw new OrchestrationException(
                    "Failed to load booking: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
        }

        principal.requireCanManageFacility(booking.organisationId(), booking.facilityId());

        if (!"CANCELLED".equals(booking.status())) {
            try {
                bookingServiceClient.cancelBooking(bookingId, cancellationReason);
            } catch (BookingServiceClient.RetryableBookingServiceException e) {
                logger.error("Critical: booking cancellation failed with uncertain outcome for bookingId={}", bookingId);
                throw new OrchestrationException(
                        "Booking cancellation outcome is unknown after downstream failure. Retry this request.",
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        true,
                        e);
            } catch (BookingServiceClient.BookingServiceException e) {
                logger.error("Booking service rejected cancellation for bookingId={} with HTTP status {}",
                        bookingId, e.getStatusCode());
                throw new OrchestrationException(
                        "Failed to cancel booking: " + e.getMessage(), e.getStatusCode(), e.getReasonCode(), e);
            }
        }

        try {
            List<UUID> released = carerServiceClient.releaseBookingBlocks(bookingId);
            logger.info("Released {} availability block(s) for cancelled bookingId={}", released.size(), bookingId);
            return released.isEmpty() ? null : released.getFirst();
        } catch (Exception e) {
            logger.error("Critical: bookingId={} was cancelled but releasing carer availability block failed", bookingId);
            throw new OrchestrationException(
                    "Booking was cancelled but releasing carer availability block failed. Retry this request.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        }
    }

    private void rollbackCarerRemoval(UUID bookingId, UUID carerId, String rollbackBookKey) {
        try {
            logger.info("Rolling back carer removal for bookingId={}", bookingId);
            bookingServiceClient.reconcileBookCarer(bookingId, carerId, rollbackBookKey);
            logger.info("Successfully rolled back carer removal for bookingId={}", bookingId);
        } catch (Exception rollbackException) {
            logger.error("Critical: booking removal rollback failed for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Carer removal failed and rollback failed. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    rollbackException);
        }
    }

    public static class OrchestrationException extends DownstreamServiceException {
        public OrchestrationException(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        public OrchestrationException(String message, int statusCode, String reasonCode, Throwable cause) {
            super(message, statusCode, false, reasonCode, cause);
        }

        public OrchestrationException(String message, int statusCode, boolean unknownOutcome, Throwable cause) {
            super(message, statusCode, unknownOutcome, cause);
        }
    }
}
