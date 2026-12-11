package com.healthcare.staffing.orchestration.service;

import com.healthcare.staffing.orchestration.client.BookingServiceClient;
import com.healthcare.staffing.orchestration.client.CarerServiceClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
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
     * This method implements the two-phase operation with rollback on failure.
     */
    public void assignCarerToBooking(UUID bookingId, UUID carerId, String bookedBy, 
                                   LocalDateTime startTime, LocalDateTime endTime) {
        logger.info("Starting carer assignment orchestration");
        
        try {
            // Phase 1: Book the carer in the booking service
            logger.info("Booking carer in booking service");
            bookingServiceClient.bookCarer(bookingId, carerId, bookedBy);
            
            try {
                // Phase 2: Block carer availability
                logger.info("Blocking carer availability");
                carerServiceClient.blockAvailability(carerId, bookingId, startTime, endTime, bookedBy);
                
                logger.info("Successfully completed carer assignment orchestration");
                    
            } catch (CarerServiceClient.CarerServiceException e) {
                // Phase 2 failed - rollback phase 1
                logger.error("Carer availability update failed; initiating booking rollback");
                
                try {
                    logger.info("Rolling back booking assignment");
                    bookingServiceClient.pulloutCarer(bookingId, carerId, "System rollback", "SYSTEM");
                    logger.info("Successfully rolled back booking assignment");
                } catch (Exception rollbackException) {
                    logger.error("Critical: booking rollback failed; manual intervention required");
                    throw new OrchestrationException(
                        "Carer assignment failed and rollback failed. Manual intervention required.", 
                        rollbackException);
                }
                
                throw new OrchestrationException("Carer not available: " + e.getMessage(), e);
            }
            
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1 failed - no rollback needed
            logger.error("Booking service rejected carer assignment");
            throw new OrchestrationException("Booking not available: " + e.getMessage(), e);
        }
    }
    
    /**
     * Orchestrates the removal of a carer from a booking.
     * This method implements the two-phase operation for pullout.
     */
    public void removeCarerFromBooking(UUID bookingId, UUID carerId, String pulloutReason, String pulloutBy) {
        logger.info("Starting carer removal orchestration");
        
        try {
            // Phase 1: Remove carer from booking service
            logger.info("Removing carer from booking service");
            bookingServiceClient.pulloutCarer(bookingId, carerId, pulloutReason, pulloutBy);
            
            try {
                // Phase 2: Unblock carer availability
                logger.info("Unblocking carer availability");
                carerServiceClient.unblockAvailability(carerId, bookingId, pulloutBy);
                
                logger.info("Successfully completed carer removal orchestration");
                    
            } catch (CarerServiceClient.CarerServiceException e) {
                // Phase 2 failed - rollback phase 1
                logger.error("Carer availability unblock failed; initiating booking rollback");
                
                try {
                    logger.info("Rolling back carer removal");
                    bookingServiceClient.bookCarer(bookingId, carerId, pulloutBy);
                    logger.info("Successfully rolled back carer removal");
                } catch (Exception rollbackException) {
                    logger.error("Critical: booking removal rollback failed; manual intervention required");
                    throw new OrchestrationException(
                        "Carer removal failed and rollback failed. Manual intervention required.", 
                        rollbackException);
                }
                
                throw new OrchestrationException("Failed to unblock carer availability: " + e.getMessage(), e);
            }
            
        } catch (BookingServiceClient.BookingServiceException e) {
            // Phase 1 failed - no rollback needed
            logger.error("Booking service rejected carer removal");
            throw new OrchestrationException("Failed to remove carer from booking: " + e.getMessage(), e);
        }
    }
    
    public static class OrchestrationException extends RuntimeException {
        public OrchestrationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
