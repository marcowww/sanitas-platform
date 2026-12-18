package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.orchestration.security.ServiceTokenAcquisitionException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class BookingOrchestrationService {
    
    private static final Logger logger = LoggerFactory.getLogger(BookingOrchestrationService.class);
    
    private final BookingServiceClient bookingServiceClient;
    private final CarerServiceClient carerServiceClient;
    
    @Autowired
    public BookingOrchestrationService(BookingServiceClient bookingServiceClient, 
                                     CarerServiceClient carerServiceClient) {
        this.bookingServiceClient = bookingServiceClient;
        this.carerServiceClient = carerServiceClient;
    }
    
    /**
     * Orchestrates the assignment of a carer to a booking.
     * Phase 1 transitions the booking to BOOKED in booking-service (locking its shift times against
     * OPEN-booking edits), Phase 1b loads and verifies the authoritative booking state and shift
     * window (rejecting client-supplied time spoofing and confirming the shift is still BOOKED to
     * this carer), and Phase 2 blocks carer availability using those authoritative times.
     * Full multi-step distributed coordination and reconciliation remain tracked in RM-11 (#9).
     */
    public void assignCarerToBooking(UUID bookingId, UUID carerId, String bookedBy) {
        assignCarerToBooking(bookingId, carerId, bookedBy, null);
    }

    public void assignCarerToBooking(UUID bookingId, UUID carerId, String bookedBy, String rawIdempotencyKey) {
        String rootKey = IdempotencyKeys.resolveOrGenerateRootKey(rawIdempotencyKey);
        String bookKey = IdempotencyKeys.derive(rootKey, ":book");
        String blockKey = IdempotencyKeys.derive(rootKey, ":block");
        String rollbackUnblockKey = IdempotencyKeys.derive(rootKey, ":rollback-unblock");
        String rollbackPulloutKey = IdempotencyKeys.derive(rootKey, ":rollback-pullout");

        logger.info("Starting carer assignment orchestration for bookingId={}", bookingId);
        
        try {
            // Phase 1: Book the carer in the booking service (locks the shift into BOOKED)
            logger.info("Booking carer in booking service for bookingId={}", bookingId);
            bookingServiceClient.bookCarer(bookingId, carerId, bookedBy, bookKey);
        } catch (BookingServiceClient.RetryableBookingServiceException e) {
            // Phase 1 failed with an uncertain retryable error (5xx / timeout): a timed-out attempt
            // may have committed BOOKED, so attempt tokenized cleanup pullout before failing.
            logger.error("Booking service failed with uncertain outcome for bookingId={}; attempting tokenized cleanup", bookingId);
            reconcilePossibleBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException("Booking not available: " + e.getMessage(), e.getStatusCode(), e);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Definite 4xx rejection or open circuit breaker (call never sent) - no rollback needed
            logger.error("Booking service rejected carer assignment for bookingId={}", bookingId);
            throw new OrchestrationException("Booking not available: " + e.getMessage(), e.getStatusCode(), e);
        }

        try {
            // Phase 1b: Load authoritative shift times and verify the assignment is still owned by this carer
            BookingSummary booking = bookingServiceClient.getBooking(bookingId);
            if (!"BOOKED".equals(booking.status()) || !carerId.equals(booking.assignedCarerId())) {
                logger.warn("Booking {} changed state before availability blocking (status={}); skipping compensation",
                        bookingId, booking.status());
                throw new OrchestrationException(
                        "Booking assignment is no longer active for this carer",
                        HttpStatus.CONFLICT.value(),
                        null);
            }

            // Phase 2: Block carer availability using authoritative shift times
            logger.info("Blocking carer availability for bookingId={}", bookingId);
            carerServiceClient.blockAvailability(
                    carerId, bookingId, booking.startTime(), booking.endTime(), bookedBy, blockKey);

            logger.info("Successfully completed carer assignment orchestration for bookingId={}", bookingId);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1b failed after Phase 1 succeeded - rollback phase 1
            logger.error("Failed to load authoritative booking details for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException("Failed to load booking details: " + e.getMessage(), e.getStatusCode(), e);
        } catch (CarerServiceClient.RetryableCarerServiceException e) {
            // Phase 2 failed with an uncertain retryable error (5xx / timeout): carer-service may have
            // committed right at timeout, so reconcile any possible availability block before rolling back Phase 1.
            logger.error("Carer availability update failed with uncertain outcome for bookingId={}; reconciling block before booking rollback", bookingId);
            reconcilePossibleAvailabilityBlock(carerId, bookingId, rollbackUnblockKey);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException("Carer not available: " + e.getMessage(), e.getStatusCode(), e);
        } catch (CarerServiceClient.CarerServiceException e) {
            // Definite 4xx rejection or open circuit breaker (call never sent) - no cleanup unblock needed
            logger.error("Carer availability update failed for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw new OrchestrationException("Carer not available: " + e.getMessage(), e.getStatusCode(), e);
        } catch (ServiceTokenAcquisitionException e) {
            // Token acquisition failed AFTER Phase 1 committed BOOKED; Phase 1b/2 was never sent,
            // so attempt booking rollback (which will surface 500 outcome=UNKNOWN if auth remains unavailable).
            logger.error("Service token acquisition failed after Phase 1 booked bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId, rollbackPulloutKey, bookKey);
            throw e;
        }
    }

    private void reconcilePossibleBookingAssignment(
            UUID bookingId, UUID carerId, String rollbackPulloutKey, String expectedAssignmentToken) {
        try {
            logger.info("Attempting tokenized cleanup pullout after uncertain Phase 1 failure for bookingId={}", bookingId);
            bookingServiceClient.pulloutCarer(
                    bookingId, carerId, "System rollback", "SYSTEM", rollbackPulloutKey, expectedAssignmentToken);
            logger.info("Tokenized cleanup pullout succeeded for bookingId={}", bookingId);
        } catch (BookingServiceClient.BookingClientException cleanupException) {
            int status = cleanupException.getStatusCode();
            if (status == HttpStatus.CONFLICT.value() || status == HttpStatus.NOT_FOUND.value()) {
                // 409 (not BOOKED / different carer / different token / version conflict) or 404 indicates
                // no assignment under this token is currently active; late commits from a still-in-flight
                // timed-out /book request remain covered by durable saga reconciliation (#9 / RM-11).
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

    private void reconcilePossibleAvailabilityBlock(UUID carerId, UUID bookingId, String rollbackUnblockKey) {
        try {
            logger.info("Attempting cleanup availability unblock after uncertain Phase 2 failure for bookingId={}", bookingId);
            carerServiceClient.unblockAvailability(carerId, bookingId, "SYSTEM", rollbackUnblockKey);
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
            bookingServiceClient.pulloutCarer(
                    bookingId, carerId, "System rollback", "SYSTEM", rollbackPulloutKey, expectedAssignmentToken);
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
     * This method implements the two-phase operation for pullout.
     */
    public void removeCarerFromBooking(UUID bookingId, UUID carerId, String pulloutReason, String pulloutBy) {
        removeCarerFromBooking(bookingId, carerId, pulloutReason, pulloutBy, null);
    }

    public void removeCarerFromBooking(
            UUID bookingId, UUID carerId, String pulloutReason, String pulloutBy, String rawIdempotencyKey) {
        String rootKey = IdempotencyKeys.resolveOrGenerateRootKey(rawIdempotencyKey);
        String pulloutKey = IdempotencyKeys.derive(rootKey, ":pullout");
        String unblockKey = IdempotencyKeys.derive(rootKey, ":unblock");
        String rollbackBookKey = IdempotencyKeys.derive(rootKey, ":rollback-book");

        logger.info("Starting carer removal orchestration for bookingId={}", bookingId);
        
        try {
            // Phase 1: Remove carer from booking service
            logger.info("Removing carer from booking service for bookingId={}", bookingId);
            bookingServiceClient.pulloutCarer(bookingId, carerId, pulloutReason, pulloutBy, pulloutKey, null);
        } catch (BookingServiceClient.RetryableBookingServiceException e) {
            // Uncertain retryable failure on Phase 1 pullout: booking may have reverted to OPEN while
            // the carer availability block remains; surface UNKNOWN rather than claiming clean failure.
            logger.error("Critical: carer pullout failed with uncertain outcome for bookingId={}; manual intervention required", bookingId);
            throw new OrchestrationException(
                    "Carer removal outcome is unknown after downstream failure. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Definite 4xx rejection or open circuit breaker - no rollback needed
            logger.error("Booking service rejected carer removal for bookingId={}", bookingId);
            throw new OrchestrationException("Failed to remove carer from booking: " + e.getMessage(), e.getStatusCode(), e);
        }

        try {
            // Phase 2: Unblock carer availability
            logger.info("Unblocking carer availability for bookingId={}", bookingId);
            carerServiceClient.unblockAvailability(carerId, bookingId, pulloutBy, unblockKey);

            logger.info("Successfully completed carer removal orchestration for bookingId={}", bookingId);
        } catch (CarerServiceClient.CarerClientException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND.value()) {
                // Availability block is already absent: desired removal post-condition is satisfied
                logger.warn("Availability block already absent during carer removal for bookingId={}; treating unblock as satisfied", bookingId);
                return;
            }
            // Definite non-404 client error: block was not removed, so roll back Phase 1
            logger.error("Carer availability unblock rejected for bookingId={} with HTTP status {}; initiating booking rollback",
                    bookingId, e.getStatusCode());
            rollbackCarerRemoval(bookingId, carerId, pulloutBy, rollbackBookKey);
            throw new OrchestrationException("Failed to unblock carer availability: " + e.getMessage(), e.getStatusCode(), e);
        } catch (CarerServiceClient.RetryableCarerServiceException e) {
            // Uncertain 5xx/timeout failure: unblock may have committed; do NOT re-book blindly (would risk
            // leaving the shift BOOKED without an availability block). Surface UNKNOWN for reconciliation (#9 / RM-11).
            logger.error("Critical: carer availability unblock failed with uncertain outcome for bookingId={}; skipping re-book", bookingId);
            throw new OrchestrationException(
                    "Carer availability unblock outcome is unknown; booking was pulled out without re-booking. Manual intervention required.",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    true,
                    e);
        } catch (CarerServiceClient.CarerServiceException e) {
            // Open circuit breaker (call never sent) - safe to roll back Phase 1
            logger.error("Carer availability unblock failed for bookingId={}; initiating booking rollback", bookingId);
            rollbackCarerRemoval(bookingId, carerId, pulloutBy, rollbackBookKey);
            throw new OrchestrationException("Failed to unblock carer availability: " + e.getMessage(), e.getStatusCode(), e);
        } catch (ServiceTokenAcquisitionException e) {
            // Token acquisition failed AFTER Phase 1 pullout committed; Phase 2 unblock was never sent,
            // so attempt booking rollback (which will surface 500 outcome=UNKNOWN if auth remains unavailable).
            logger.error("Service token acquisition failed after Phase 1 pullout for bookingId={}; initiating booking rollback", bookingId);
            rollbackCarerRemoval(bookingId, carerId, pulloutBy, rollbackBookKey);
            throw e;
        }
    }

    private void rollbackCarerRemoval(UUID bookingId, UUID carerId, String pulloutBy, String rollbackBookKey) {
        try {
            logger.info("Rolling back carer removal for bookingId={}", bookingId);
            bookingServiceClient.bookCarer(bookingId, carerId, pulloutBy, rollbackBookKey);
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

        public OrchestrationException(String message, int statusCode, boolean unknownOutcome, Throwable cause) {
            super(message, statusCode, unknownOutcome, cause);
        }
    }
}
