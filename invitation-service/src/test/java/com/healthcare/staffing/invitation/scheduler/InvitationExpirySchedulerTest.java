package com.healthcare.staffing.invitation.scheduler;

import com.healthcare.staffing.invitation.service.InvitationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
}
