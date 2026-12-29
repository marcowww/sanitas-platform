package com.healthcare.staffing.invitation.scheduler;

import com.healthcare.staffing.invitation.service.InvitationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically expires overdue {@code PENDING} invitations whose {@code expiresAt <= now}
 * and emits v1 {@code InvitationExpired} events (PF-15 / #41).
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
}
