package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.InvitationLock;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.repository.InvitationLockRepository;
import com.healthcare.staffing.booking.repository.ShiftRequestRepository;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The one way in for every command that can change who may have a shift (#80): lock the shift's row,
 * check, write, and {@link #save}, in one transaction. Whoever locks the row first wins, and the other
 * command sees the result.
 *
 * <p>A command that needs more than the shift's row locks the carer's row first, then the shift's, so
 * that two commands can't wait for each other.</p>
 */
@Component
public class ShiftGate {

    static final String SYSTEM_ACTOR = "SYSTEM:booking-service";

    private final BookingRepository bookings;
    private final ShiftRequestRepository requests;
    private final InvitationLockRepository invitationLocks;
    private final OpenMarkPublisher openMarkPublisher;
    private final EntityManager entityManager;
    private final Clock clock;

    public ShiftGate(BookingRepository bookings,
                     ShiftRequestRepository requests,
                     InvitationLockRepository invitationLocks,
                     OpenMarkPublisher openMarkPublisher,
                     EntityManager entityManager,
                     Clock clock) {
        this.bookings = bookings;
        this.requests = requests;
        this.invitationLocks = invitationLocks;
        this.openMarkPublisher = openMarkPublisher;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    /** A locked shift, its requests that are still waiting or chosen, and the time all checks use. */
    public record LockedShift(Booking booking, List<ShiftRequest> active, Instant now) {
    }

    /** Locks the shift and ends its overdue requests, so that a late job never makes one count. */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedShift lock(UUID bookingId) {
        Booking booking = bookings.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));
        LockedShift shift = new LockedShift(
                booking, new ArrayList<>(requests.findActive(bookingId)), now());
        boolean expired = end(shift, request -> request.isOverdue(shift.now()),
                request -> request.expire(booking.getTermsVersion(), SYSTEM_ACTOR, shift.now()));
        if (expired) {
            save(shift);
        }
        return shift;
    }

    /** Ends the chosen requests, and reopens the shift when nobody holds it any more. */
    public boolean end(LockedShift shift, java.util.function.Predicate<ShiftRequest> which, Consumer<ShiftRequest> how) {
        List<ShiftRequest> ending = shift.active().stream().filter(which).toList();
        ending.forEach(how);
        shift.active().removeAll(ending);
        reopenIfNobodyHolds(shift);
        return !ending.isEmpty();
    }

    public void reopenIfNobodyHolds(LockedShift shift) {
        if (shift.booking().getStatus() == Booking.BookingStatus.HELD
                && shift.active().stream().noneMatch(ShiftRequest::holdsShift)) {
            shift.booking().setStatus(Booking.BookingStatus.OPEN);
        }
    }

    /**
     * Saves the shift and always raises its version, also when only a request or a lock changed. Tells
     * the lists of open shifts after the commit when carers should start or stop seeing it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Booking save(LockedShift shift) {
        Booking booking = shift.booking();
        if (booking.isOpenOrHeld()) {
            booking.changeOpenToCarers(booking.getStatus() == Booking.BookingStatus.OPEN
                    && !invitationLocks.isInvitedTo(booking.getId(), shift.now()));
        }
        Long before = booking.getVersion();
        Booking saved = bookings.saveAndFlush(booking);
        if (before != null && before.equals(saved.getVersion())) {
            entityManager.lock(saved, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        if (saved.isOpenMarkUnsent()) {
            openMarkPublisher.publishAfterCommit(saved.getId());
        }
        return saved;
    }

    /** Ends overdue requests and corrects the open mark. Does nothing when both are already right. */
    @Transactional
    public void settle(UUID bookingId) {
        LockedShift shift = lock(bookingId);
        Booking booking = shift.booking();
        if (booking.getStatus() == Booking.BookingStatus.OPEN
                && booking.isOpenToCarers() == isInvitedTo(shift)) {
            save(shift);
        }
    }

    public boolean isInvitedTo(LockedShift shift) {
        return invitationLocks.isInvitedTo(shift.booking().getId(), shift.now());
    }

    /** True while this carer's time may still be blocked, or get blocked, for an earlier request. */
    public boolean isTimeNotReleased(LockedShift shift, UUID carerId) {
        return requests.isTimeNotReleased(shift.booking().getId(), carerId);
    }

    /** A carer may read a shift that is closed to others only for their own request or invitation. */
    public boolean isRequestedOrInvited(UUID bookingId, UUID carerId) {
        Instant now = now();
        return requests.findActive(bookingId).stream()
                .anyMatch(request -> request.getCarerId().equals(carerId) && !request.isOverdue(now))
                || invitationLocks.isInvited(bookingId, carerId, now);
    }

    /** {@link #isRequestedOrInvited} for lists. */
    public Predicate ownRequest(Root<Booking> booking, CriteriaQuery<?> query, CriteriaBuilder cb, UUID carerId) {
        Subquery<Integer> own = query.subquery(Integer.class);
        Root<ShiftRequest> request = own.from(ShiftRequest.class);
        return cb.exists(own.select(cb.literal(1)).where(
                cb.equal(request.get("bookingId"), booking.get("id")),
                cb.equal(request.get("carerId"), carerId),
                cb.or(
                        cb.equal(request.get("state"), ShiftRequest.State.CHOSEN),
                        cb.and(
                                cb.equal(request.get("state"), ShiftRequest.State.WAITING),
                                cb.greaterThan(request.get("deadline"), now())))));
    }

    public Predicate ownInvitation(Root<Booking> booking, CriteriaQuery<?> query, CriteriaBuilder cb, UUID carerId) {
        Subquery<Integer> own = query.subquery(Integer.class);
        Root<InvitationLock> lock = own.from(InvitationLock.class);
        return cb.exists(own.select(cb.literal(1)).where(
                cb.equal(lock.get("bookingId"), booking.get("id")),
                cb.equal(lock.get("carerId"), carerId),
                cb.isNull(lock.get("releasedAt")),
                cb.greaterThan(lock.get("expiresAt"), now())));
    }

    /** Microseconds, like the database, so that a stored time compares exactly. */
    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
