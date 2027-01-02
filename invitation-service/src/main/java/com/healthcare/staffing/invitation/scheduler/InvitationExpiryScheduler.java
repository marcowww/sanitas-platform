package com.healthcare.staffing.invitation.scheduler;

import com.healthcare.staffing.invitation.service.InvitationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically maintains invitation lifecycle and {@code booking-service} invitation locks:
 * <ul>
 *   <li>Expires overdue {@code PENDING} invitations whose {@code expiresAt <= now} (PF-15 / #41)</li>
 *   <li>Cleans up {@code PREPARING} invitations stuck past the prepare timeout, releases pending
 *       locks, and backfills locks for pre-existing {@code PENDING} invitations (#80)</li>
 * </ul>
 */
@Component
public class InvitationExpiryScheduler {

    private static final Logger logger = LoggerFactory.getLogger(InvitationExpiryScheduler.class);

    private final InvitationService invitationService;

    public InvitationExpiryScheduler(InvitationService invitationService) {
        this.invitationService = invitationService;
    }

    @Scheduled(fixedDelayString = "${sanitas.invitations.expiry-poll-interval-ms:60000}")
    public void expireOverdueInvitations() {
        int expiredCount = invitationService.expireOverdueInvitationsBatch();
        if (expiredCount > 0) {
            logger.info("Scheduled expiry job transitioned {} overdue invitation(s) to EXPIRED", expiredCount);
        }
    }

    @Scheduled(fixedDelayString = "${sanitas.invitations.lock-maintenance-poll-interval-ms:30000}")
    public void maintainInvitationLocks() {
        int cleanedCount = invitationService.cleanupStuckPreparingInvitationsBatch();
        int releasedCount = invitationService.retryPendingLockReleasesBatch();
        int backfilledCount = invitationService.backfillMissingInvitationLocksBatch();
        if (cleanedCount > 0 || releasedCount > 0 || backfilledCount > 0) {
            logger.info("Lock maintenance completed (cleanedPreparing={}, retriedReleases={}, backfilled={})",
                    cleanedCount, releasedCount, backfilledCount);
        }
    }
}
