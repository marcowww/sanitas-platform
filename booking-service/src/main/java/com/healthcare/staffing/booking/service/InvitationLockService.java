package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.InvitationLock;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.repository.InvitationLockRepository;
import com.healthcare.staffing.booking.service.ShiftGate.LockedShift;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Lets invitation-service close a shift to other carers before an invitation goes out (#80). An
 * invitation and a carer's own request never wait on one shift at the same time (A-07).
 */
@Service
@Transactional
public class InvitationLockService {

    private final ShiftGate gate;
    private final InvitationLockRepository locks;

    public InvitationLockService(ShiftGate gate, InvitationLockRepository locks) {
        this.gate = gate;
        this.locks = locks;
    }

    /**
     * Locks a shift for one invitation. Several invitations can each have a lock on the same shift.
     *
     * @param termsVersion   the terms invitation-service checked. Only empty when invitation-service
     *                       asks by itself, for an invitation that was sent before locks existed
     * @param declineWaiting declines the waiting carers in the same step, as "only to invite someone else"
     */
    public void lock(SanitasPrincipal principal, UUID invitationId, UUID bookingId, UUID carerId,
                     Instant requestedExpiry, Long termsVersion, boolean declineWaiting) {
        Instant expiresAt = requestedExpiry.truncatedTo(ChronoUnit.MICROS);
        boolean byService = principal.isSystemInvitationLocker();
        if (byService && declineWaiting) {
            throw new DomainValidationException("Only a manager can decline the waiting carers");
        }
        if (!byService && termsVersion == null) {
            throw new DomainValidationException("termsVersion is required");
        }

        LockedShift shift = gate.lock(bookingId);
        Booking booking = shift.booking();
        if (!byService) {
            principal.requireCanManageFacility(booking.getOrganisationId(), booking.getFacilityId());
        }
        String actor = principal.auditActor();

        InvitationLock existing = locks.findById(invitationId).orElse(null);
        if (existing != null) {
            requireSameInvitation(existing, bookingId, carerId);
            if (existing.getReleasedAt() != null) {
                throw refused(ConflictReasonCodes.INVITATION_NOT_PENDING, "This invitation has already ended");
            }
            if (!existing.getExpiresAt().equals(expiresAt)) {
                throw new DomainConflictException("This invitation is already locked with another end time");
            }
        }
        if (!expiresAt.isAfter(shift.now())) {
            throw refused(ConflictReasonCodes.INVITATION_EXPIRED, "This invitation has expired");
        }
        if (!booking.isOpenOrHeld()) {
            throw refused(ConflictReasonCodes.SHIFT_NOT_OPEN, "This shift is no longer open");
        }
        if (termsVersion != null && termsVersion != booking.getTermsVersion()) {
            throw refused(ConflictReasonCodes.SHIFT_TERMS_CHANGED, "This shift has changed");
        }
        if (existing != null) {
            return;
        }
        if (!shift.active().isEmpty()) {
            if (!declineWaiting) {
                throw refused(ConflictReasonCodes.CARERS_WAITING, "Carers are waiting for an answer on this shift");
            }
            if (shift.active().stream().anyMatch(r -> r.getTimeState() == ShiftRequest.TimeState.RESERVING)) {
                throw refused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, "A carer's time is being reserved");
            }
            gate.end(shift, waiting -> true, waiting -> waiting.decline(
                    null, true, booking.getTermsVersion(), actor, shift.now()));
            booking.setUpdatedBy(actor);
        }
        locks.save(InvitationLock.active(invitationId, bookingId, carerId, expiresAt, actor, shift.now()));
        gate.save(shift);
    }

    /** Also leaves a mark when there is no lock yet, in case the request for it is still on its way. */
    public void release(SanitasPrincipal principal, UUID invitationId, UUID bookingId, UUID carerId) {
        if (!principal.isSystemInvitationLocker()) {
            throw new DomainForbiddenException("Only invitation-service can release a lock");
        }
        LockedShift shift = gate.lock(bookingId);
        InvitationLock lock = locks.findById(invitationId).orElse(null);
        if (lock == null) {
            locks.save(InvitationLock.alreadyReleased(
                    invitationId, bookingId, carerId, principal.auditActor(), shift.now()));
            return;
        }
        requireSameInvitation(lock, bookingId, carerId);
        if (lock.getReleasedAt() == null) {
            lock.release(shift.now());
            gate.save(shift);
        }
    }

    private static void requireSameInvitation(InvitationLock lock, UUID bookingId, UUID carerId) {
        if (!lock.isFor(bookingId, carerId)) {
            throw new DomainConflictException("This invitation belongs to another shift or carer");
        }
    }

    private static DomainConflictException refused(String reasonCode, String message) {
        return DomainConflictException.withReasonCode(reasonCode, message);
    }
}
