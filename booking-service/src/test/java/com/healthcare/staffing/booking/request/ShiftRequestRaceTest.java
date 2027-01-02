package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.shared.error.DomainConflictException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two things at the same moment, with really overlapping calls on a real database. Each side gets a
 * head start in half of the rounds, and a race that one side always wins fails: it wasn't tested.
 */
class ShiftRequestRaceTest extends ShiftRequestTestBase {

    private static final int ROUNDS = Integer.parseInt(System.getenv().getOrDefault("TEST_RACE_ROUNDS", "30"));
    private static final ExecutorService THREADS = Executors.newFixedThreadPool(2);

    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();

    @AfterAll
    static void stopThreads() {
        THREADS.shutdownNow();
    }

    /** One round: prepares a shift, and says what both sides do with it. */
    private interface Round {
        Sides prepare();
    }

    private record Sides(UUID shift, Runnable first, Runnable second) {
    }

    /**
     * Exactly one side may succeed. The other must get a refusal with a reason, not an error. Two rounds
     * go one after the other, so that each side wins at least once; who wins the others is chance.
     */
    private void race(String name, Round round) throws Exception {
        assertEquals(List.of(true, false), inOrder(round.prepare(), true), name + ": first side first");
        assertEquals(List.of(false, true), inOrder(round.prepare(), false), name + ": second side first");
        int firstWon = 0;
        for (int i = 0; i < ROUNDS; i++) {
            Sides sides = round.prepare();
            CyclicBarrier start = new CyclicBarrier(2);
            boolean headStart = i % 2 == 0;
            Future<Boolean> first = THREADS.submit(() -> attempt(start, !headStart, sides.first()));
            Future<Boolean> second = THREADS.submit(() -> attempt(start, headStart, sides.second()));
            boolean firstSucceeded = first.get(20, TimeUnit.SECONDS);
            boolean secondSucceeded = second.get(20, TimeUnit.SECONDS);
            assertTrue(firstSucceeded ^ secondSucceeded,
                    name + " round " + i + ": first=" + firstSucceeded + ", second=" + secondSucceeded);
            firstWon += firstSucceeded ? 1 : 0;
            assertShiftMakesSense(sides.shift());
            deleteEverythingBetweenRounds();
        }
        System.out.printf("RACE %s: first won %d, second won %d of %d%n", name, firstWon, ROUNDS - firstWon, ROUNDS);
    }

    private List<Boolean> inOrder(Sides sides, boolean firstSideFirst) {
        boolean earlier = succeeds(firstSideFirst ? sides.first() : sides.second());
        boolean later = succeeds(firstSideFirst ? sides.second() : sides.first());
        assertShiftMakesSense(sides.shift());
        deleteEverythingBetweenRounds();
        return firstSideFirst ? List.of(earlier, later) : List.of(later, earlier);
    }

    private static boolean attempt(CyclicBarrier start, boolean wait, Runnable command) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        if (wait) {
            LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(2_000_000));
        }
        return succeeds(command);
    }

    private static boolean succeeds(Runnable command) {
        try {
            command.run();
            return true;
        } catch (DomainConflictException e) {
            assertNotNull(e.getReasonCode());
            return false;
        }
    }

    private void assertShiftMakesSense(UUID shiftId) {
        Booking shift = booking(shiftId);
        List<ShiftRequest> active = requests.findActive(shiftId);
        long holders = active.stream().filter(ShiftRequest::holdsShift).count();
        boolean invited = locks.isInvitedTo(shiftId, clock.now);
        assertEquals(shift.getStatus() == Booking.BookingStatus.HELD ? 1 : 0, holders);
        assertFalse(invited && !active.isEmpty(), "A carer waits while an invitation is unanswered");
        if (!shift.isOpenOrHeld()) {
            assertTrue(active.isEmpty(), "A carer waits for a shift that is " + shift.getStatus());
        } else {
            assertEquals(shift.getStatus() == Booking.BookingStatus.OPEN && !invited, shift.isOpenToCarers());
        }
        long accepted = requests.findAll().stream()
                .filter(r -> r.getBookingId().equals(shiftId) && r.getState() == State.ACCEPTED).count();
        assertTrue(accepted <= 1);
    }

    private void deleteEverythingBetweenRounds() {
        locks.deleteAll();
        requests.deleteAll();
        bookings.deleteAll();
    }

    @Test
    void twoCarersTakeOneShift() throws Exception {
        race("two carers, one shift", () -> {
            UUID shift = shift();
            return new Sides(shift, () -> ask(shift, anna), () -> ask(shift, ben));
        });
    }

    @Test
    void aCarerTakesItAndAManagerInvites() throws Exception {
        race("take and invite", () -> {
            UUID shift = shift();
            return new Sides(shift, () -> ask(shift, anna), () -> invite(UUID.randomUUID(), shift, ben, false));
        });
    }

    @Test
    void aCarerAppliesAndAManagerInvites() throws Exception {
        homeUses(ShiftSettings.Way.APPLY);
        race("apply and invite", () -> {
            UUID shift = shift();
            return new Sides(shift, () -> ask(shift, anna), () -> invite(UUID.randomUUID(), shift, ben, false));
        });
    }

    @Test
    void oneCarerTakesTwoShifts() throws Exception {
        race("one carer, two shifts", () -> {
            UUID shift = shift();
            UUID other = shift(NOW.plus(Duration.ofDays(5)));
            return new Sides(shift, () -> ask(shift, anna), () -> ask(other, anna));
        });
    }

    @Test
    void aCarerTakesItAndAManagerBooksSomeoneDirectly() throws Exception {
        race("take and book directly", () -> {
            UUID shift = shift();
            return new Sides(shift, () -> ask(shift, anna), () -> bookingService.bookCarer(MANAGER, shift, ben));
        });
    }

    @Test
    void twoManagersBookDifferentCarersDirectly() throws Exception {
        race("two direct bookings", () -> {
            UUID shift = shift();
            return new Sides(shift, () -> bookingService.bookCarer(MANAGER, shift, anna),
                    () -> bookingService.bookCarer(ADMIN, shift, ben));
        });
    }

    @Test
    void theManagerAcceptsAndTheCarerWithdraws() throws Exception {
        race("accept and withdraw", () -> {
            UUID shift = shift();
            ShiftRequestTicket held = hold(shift, anna);
            return new Sides(shift, () -> requestService.confirm(MANAGER, held.id(), 1),
                    () -> requestService.end(carer(anna), held.id(), Ending.WITHDRAWN, null, null));
        });
    }

    @Test
    void twoManagersAnswerDifferently() throws Exception {
        race("accept and decline", () -> {
            UUID shift = shift();
            ShiftRequestTicket held = hold(shift, anna);
            return new Sides(shift, () -> requestService.confirm(MANAGER, held.id(), 1),
                    () -> requestService.end(ADMIN, held.id(), Ending.DECLINED, null, null));
        });
    }

    @Test
    void twoManagersChooseDifferentCarers() throws Exception {
        homeUses(ShiftSettings.Way.APPLY);
        race("two managers choose", () -> {
            UUID shift = shift();
            ShiftRequestTicket annas = ask(shift, anna);
            ShiftRequestTicket bens = ask(shift, ben);
            return new Sides(shift, () -> requestService.choose(MANAGER, annas.id()),
                    () -> requestService.choose(ADMIN, bens.id()));
        });
    }

    @Test
    void oneManagerAcceptsAndAnotherDeclinesAllAndInvites() throws Exception {
        race("accept and decline-and-invite", () -> {
            UUID shift = shift();
            ShiftRequestTicket held = hold(shift, anna);
            return new Sides(shift, () -> requestService.confirm(MANAGER, held.id(), 1),
                    () -> invite(UUID.randomUUID(), shift, ben, true));
        });
    }

    @Test
    void aSlowTakeFinishesWhileTheRepairJobUndoesIt() throws Exception {
        race("reserve and repair", () -> {
            clock.now = NOW;
            UUID shift = shift();
            ShiftRequestTicket asked = ask(shift, anna);
            later(Duration.ofSeconds(60));
            return new Sides(shift, () -> requestService.reserve(carer(anna), asked.id(), 1), () -> {
                // The repair job doesn't fail when it is too late: it reports what happened
                if (requestService.repair(REPAIR_JOB, asked.id(), 1).state() != State.CLOSED) {
                    throw DomainConflictException.withReasonCode("TOO_LATE", "Nothing left to repair");
                }
            });
        });
    }

    /** Here both may succeed, one after the other, so only the result is checked. */
    @Test
    void theManagerAcceptsWhileTheTermsChange() throws Exception {
        int booked = 0;
        for (int i = 0; i < ROUNDS; i++) {
            UUID shift = shift();
            ShiftRequestTicket held = hold(shift, anna);
            CyclicBarrier start = new CyclicBarrier(2);
            boolean headStart = i % 2 == 0;
            Future<Boolean> accept = THREADS.submit(
                    () -> attempt(start, !headStart, () -> requestService.confirm(MANAGER, held.id(), 1)));
            Future<Boolean> change = THREADS.submit(() -> {
                try {
                    return attempt(start, headStart, () -> change(shift, u -> u.setLocation("Leeds")));
                } catch (AssertionError e) {
                    return false; // "can only be updated while OPEN or HELD" has no reason code
                }
            });
            boolean accepted = accept.get(20, TimeUnit.SECONDS);
            boolean changed = change.get(20, TimeUnit.SECONDS);
            assertTrue(accepted ^ changed);
            assertEquals(accepted ? "London" : "Leeds", booking(shift).getLocation());
            assertEquals(accepted ? anna : null, booking(shift).getAssignedCarerId());
            assertShiftMakesSense(shift);
            booked += accepted ? 1 : 0;
            deleteEverythingBetweenRounds();
        }
        System.out.printf("RACE accept and change: accepted %d, changed %d of %d%n", booked, ROUNDS - booked, ROUNDS);
    }
}
