package com.healthcare.staffing.invitation.domain;

import java.util.Set;

public enum InvitationStatus {
    PREPARING,
    PENDING,
    ACCEPTED,
    DECLINED,
    EXPIRED,
    WITHDRAWN,
    SUPERSEDED,
    ABORTED;

    public static final Set<InvitationStatus> ACTIVE_STATUSES = Set.of(PREPARING, PENDING);
    public static final Set<InvitationStatus> VISIBLE_STATUSES = Set.of(
            PENDING, ACCEPTED, DECLINED, EXPIRED, WITHDRAWN, SUPERSEDED);

    /** Internal lifecycle states (PREPARING, ABORTED) are never exposed via public APIs. */
    public boolean isVisible() {
        return this != PREPARING && this != ABORTED;
    }
}
