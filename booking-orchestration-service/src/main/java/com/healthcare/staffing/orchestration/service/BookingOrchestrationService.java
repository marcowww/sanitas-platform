package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import com.healthcare.staffing.orchestration.dto.BookingSummary;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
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
        logger.info("Starting carer assignment orchestration for bookingId={}", bookingId);
        
        try {
            // Phase 1: Book the carer in the booking service (locks the shift into BOOKED)
            logger.info("Booking carer in booking service for bookingId={}", bookingId);
            bookingServiceClient.bookCarer(bookingId, carerId, bookedBy);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1 failed - no rollback needed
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
                    carerId, bookingId, booking.startTime(), booking.endTime(), bookedBy);

            logger.info("Successfully completed carer assignment orchestration for bookingId={}", bookingId);
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1b failed after Phase 1 succeeded - rollback phase 1
            logger.error("Failed to load authoritative booking details for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId);
            throw new OrchestrationException("Failed to load booking details: " + e.getMessage(), e.getStatusCode(), e);
        } catch (CarerServiceClient.CarerServiceException e) {
            // Phase 2 failed - rollback phase 1
            logger.error("Carer availability update failed for bookingId={}; initiating booking rollback", bookingId);
            rollbackBookingAssignment(bookingId, carerId);
            throw new OrchestrationException("Carer not available: " + e.getMessage(), e.getStatusCode(), e);
        }
    }

    private void rollbackBookingAssignment(UUID bookingId, UUID carerId) {
        try {
            logger.info("Rolling back booking assignment for bookingId={}", bookingId);
            bookingServiceClient.pulloutCarer(bookingId, carerId, "System rollback", "SYSTEM");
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
        logger.info("Starting carer removal orchestration for bookingId={}", bookingId);
        
        try {
            // Phase 1: Remove carer from booking service
            logger.info("Removing carer from booking service for bookingId={}", bookingId);
            bookingServiceClient.pulloutCarer(bookingId, carerId, pulloutReason, pulloutBy);
            
            try {
                // Phase 2: Unblock carer availability
                logger.info("Unblocking carer availability for bookingId={}", bookingId);
                carerServiceClient.unblockAvailability(carerId, bookingId, pulloutBy);
                
                logger.info("Successfully completed carer removal orchestration for bookingId={}", bookingId);
                    
            } catch (CarerServiceClient.CarerServiceException e) {
                // Phase 2 failed - rollback phase 1
                logger.error("Carer availability unblock failed for bookingId={}; initiating booking rollback", bookingId);
                
                try {
                    logger.info("Rolling back carer removal for bookingId={}", bookingId);
                    bookingServiceClient.bookCarer(bookingId, carerId, pulloutBy);
                    logger.info("Successfully rolled back carer removal for bookingId={}", bookingId);
                } catch (Exception rollbackException) {
                    logger.error("Critical: booking removal rollback failed for bookingId={}; manual intervention required", bookingId);
                    throw new OrchestrationException(
                        "Carer removal failed and rollback failed. Manual intervention required.",
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        true,
                        rollbackException);
                }
                
                throw new OrchestrationException("Failed to unblock carer availability: " + e.getMessage(), e.getStatusCode(), e);
            }
            
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1 failed - no rollback needed
            logger.error("Booking service rejected carer removal for bookingId={}", bookingId);
            throw new OrchestrationException("Failed to remove carer from booking: " + e.getMessage(), e.getStatusCode(), e);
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
