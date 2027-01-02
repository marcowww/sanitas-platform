package com.healthcare.staffing.invitation.scheduler;

import com.healthcare.staffing.invitation.service.InvitationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvitationExpirySchedulerTest {

    @Mock
    private InvitationService invitationService;

    @Test
    void scheduledTickDelegatesToBatchExpiry() {
        when(invitationService.expireOverdueInvitationsBatch()).thenReturn(2);
        InvitationExpiryScheduler scheduler = new InvitationExpiryScheduler(invitationService);

        scheduler.expireOverdueInvitations();

        verify(invitationService).expireOverdueInvitationsBatch();
    }

    @Test
    void lockMaintenanceTickRunsPreparingCleanupReleaseRetriesAndBackfillInOrder() {
        when(invitationService.cleanupStuckPreparingInvitationsBatch()).thenReturn(1);
        when(invitationService.retryPendingLockReleasesBatch()).thenReturn(2);
        when(invitationService.backfillMissingInvitationLocksBatch()).thenReturn(3);
        InvitationExpiryScheduler scheduler = new InvitationExpiryScheduler(invitationService);

        scheduler.maintainInvitationLocks();

        InOrder order = inOrder(invitationService);
        order.verify(invitationService).cleanupStuckPreparingInvitationsBatch();
        order.verify(invitationService).retryPendingLockReleasesBatch();
        order.verify(invitationService).backfillMissingInvitationLocksBatch();
    }
}
