package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.domain.ShiftRequest.CloseReason;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftRequest.TimeState;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The hold way, which is the default: the first carer keeps the shift until a manager answers. */
class HoldShiftTest extends ShiftRequestTestBase {

    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();

    @Test
    void aCarerHoldsAShiftAndTheManagerAccepts() {
        UUID shift = shift();

        ShiftRequestTicket asked = ask(shift, anna);
        assertEquals(State.WAITING, asked.state());
        assertEquals(TimeState.RESERVING, asked.timeState());
        assertEquals(NOW.plus(Duration.ofHours(12)), asked.deadline());
        assertEquals(Booking.BookingStatus.HELD, booking(shift).getStatus());
        assertNull(booking(shift).getAssignedCarerId(), "A held shift must not look booked");
        assertEquals(List.of(false), openMarks());
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                () -> requestService.confirm(MANAGER, asked.id(), asked.attempt()));

        ShiftRequestTicket held = requestService.reserve(carer(anna), asked.id(), asked.attempt());
        assertEquals(TimeState.RESERVED, held.timeState());

        ShiftRequestTicket accepted = requestService.confirm(MANAGER, asked.id(), asked.attempt());
        assertEquals(State.ACCEPTED, accepted.state());
        Booking booked = booking(shift);
        assertEquals(Booking.BookingStatus.BOOKED, booked.getStatus());
        assertEquals(anna, booked.getAssignedCarerId());
        assertEquals("manager", booked.getBookedBy());
        assertEquals(asked.assignmentToken(), booked.getAssignmentToken(),
                "Removing the carer later must name the same time block");
        BookingBooked event = assertInstanceOf(BookingBooked.class, events.getLast());
        assertEquals(anna, event.getCarerId());
        assertEquals(booked.getVersion(), event.getAggregateVersion());

        assertEquals(State.ACCEPTED, requestService.confirm(ADMIN, asked.id(), asked.attempt()).state());
        assertEquals(1, events.stream().filter(BookingBooked.class::isInstance).count());
    }

    @Test
    void anotherCarerCantTakeAHeldShift() {
        UUID shift = shift();
        ask(shift, anna);
        assertRefused(ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW, () -> ask(shift, ben));
    }

    @Test
    void theShiftReopensWhenTheCarersTimeCantBeBlocked() {
        UUID shift = shift();
        ShiftRequestTicket asked = ask(shift, anna);

        ShiftRequestTicket closed = requestService.end(
                carer(anna), asked.id(), Ending.NOT_AVAILABLE, asked.attempt(), null);

        assertEquals(State.CLOSED, closed.state());
        assertEquals(CloseReason.NOT_AVAILABLE, request(asked).getCloseReason());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(List.of(false, true), openMarks());
        assertEquals(State.WAITING, ask(shift, ben).state());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.reserve(carer(anna), asked.id(), asked.attempt()));
    }

    @Test
    void theShiftReopensWhenTheCarerTurnsOutNotToBeEligible() {
        UUID shift = shift();
        ShiftRequestTicket asked = ask(shift, anna);
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(carer(anna), asked.id(), Ending.NOT_ELIGIBLE, asked.attempt() + 1, null));

        requestService.end(carer(anna), asked.id(), Ending.NOT_ELIGIBLE, asked.attempt(), null);
        assertEquals(CloseReason.NOT_ELIGIBLE, request(asked).getCloseReason());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(State.CLOSED,
                requestService.end(carer(anna), asked.id(), Ending.NOT_ELIGIBLE, asked.attempt(), null).state());

        // Once the shift is held, only the check when a manager accepts can find this out
        ShiftRequestTicket held = ask(shift, ben);
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                () -> requestService.end(MANAGER, held.id(), Ending.NOT_ELIGIBLE, held.attempt(), null));
        requestService.reserve(carer(ben), held.id(), held.attempt());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(carer(ben), held.id(), Ending.NOT_ELIGIBLE, held.attempt(), null));
        assertEquals(State.CLOSED,
                requestService.end(MANAGER, held.id(), Ending.NOT_ELIGIBLE, held.attempt(), null).state());
    }

    @Test
    void afterAWithdrawalTheSameCarerWaitsUntilTheirTimeIsReleased() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);

        ShiftRequestTicket withdrawn = requestService.end(carer(anna), held.id(), Ending.WITHDRAWN, null, null);
        assertEquals(TimeState.RELEASING, withdrawn.timeState());
        assertFalse(withdrawn.blockMayStillArrive());
        assertEquals(NOW.plus(ShiftRequest.RELEASE_PAUSE), withdrawn.releaseNotBefore());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());

        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, () -> ask(shift, anna));
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, () -> bookingService.bookCarer(MANAGER, shift, anna));

        requestService.released(carer(anna), held.id(), held.attempt());
        ShiftRequestTicket again = ask(shift, anna);
        assertNotEquals(held.assignmentToken(), again.assignmentToken());
    }

    @Test
    void anotherCarerCanTakeTheShiftStraightAfterAWithdrawal() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        requestService.end(carer(anna), held.id(), Ending.WITHDRAWN, null, null);
        assertEquals(State.WAITING, ask(shift, ben).state());
    }

    @Test
    void aDeclineIsFinalUntilTheTermsChange() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        requestService.end(MANAGER, held.id(), Ending.DECLINED, null, " Not enough experience ");
        requestService.released(MANAGER, held.id(), held.attempt());

        assertEquals("Not enough experience",
                requestService.get(carer(anna), held.id()).declineReason());
        assertRefused(ConflictReasonCodes.REQUEST_DECLINED_BEFORE, () -> ask(shift, anna));

        change(shift, updates -> updates.setHourlyRate(new BigDecimal("25.00")));
        assertRefused(ConflictReasonCodes.REQUEST_DECLINED_BEFORE, () -> ask(shift, anna));

        change(shift, updates -> updates.setEndTime(booking(shift).getEndTime().plusSeconds(3600)));
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    /** The request outlives a change of the shift's terms version, and is declined after it. */
    @Test
    void aDeclineCountsForTheTermsAtThatMoment() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        change(shift, updates -> updates.setHourlyRate(new BigDecimal("25.00")));
        change(shift, updates -> updates.setHourlyRate(new BigDecimal("22.00")));
        assertEquals(1, booking(shift).getTermsVersion());
        assertEquals(State.WAITING, request(held).getState());

        requestService.end(MANAGER, held.id(), Ending.DECLINED, null, null);
        requestService.released(MANAGER, held.id(), held.attempt());
        assertRefused(ConflictReasonCodes.REQUEST_DECLINED_BEFORE, () -> ask(shift, anna));
    }

    /** The carer doesn't hold the shift yet, so a final decline would come before they had it. */
    @Test
    void aManagerCantDeclineWhileTheCarersTimeIsBeingReserved() {
        ShiftRequestTicket asked = ask(shift(), anna);
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                () -> requestService.end(MANAGER, asked.id(), Ending.DECLINED, null, null));
        requestService.reserve(carer(anna), asked.id(), asked.attempt());
        assertEquals(State.DECLINED,
                requestService.end(MANAGER, asked.id(), Ending.DECLINED, null, null).state());
    }

    @Test
    void theFirstAnswerCounts() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        requestService.confirm(MANAGER, held.id(), held.attempt());

        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(ADMIN, held.id(), Ending.DECLINED, null, null));
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(carer(anna), held.id(), Ending.WITHDRAWN, null, null));
        assertEquals(anna, booking(shift).getAssignedCarerId());
    }

    @Test
    void repeatingADeclineIsFineButASecondDifferentOneIsRefused() {
        ShiftRequestTicket held = hold(shift(), anna);
        requestService.end(MANAGER, held.id(), Ending.DECLINED, null, "Too far away");
        assertEquals(State.DECLINED,
                requestService.end(MANAGER, held.id(), Ending.DECLINED, null, "Too far away").state());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(ADMIN, held.id(), Ending.DECLINED, null, "Something else"));
        assertEquals("Too far away", request(held).getDeclineReason());
    }

    @Test
    void holdsAreShorterCloseToTheStartAndNeverPassIt() {
        assertEquals(NOW.plus(Duration.ofMinutes(60)),
                ask(shift(NOW.plus(Duration.ofHours(24))), anna).deadline());
        assertEquals(NOW.plus(Duration.ofHours(12)),
                ask(shift(NOW.plus(Duration.ofHours(24)).plusSeconds(1)), ben).deadline());
        assertEquals(NOW.plus(Duration.ofMinutes(20)),
                ask(shift(NOW.plus(Duration.ofMinutes(20))), UUID.randomUUID()).deadline());
    }

    @Test
    void aShiftCanBeTakenUntilFifteenMinutesBeforeTheStart() {
        UUID shift = shift(NOW.plus(Duration.ofHours(1)));
        later(Duration.ofMinutes(45).plusSeconds(1));
        assertRefused(ConflictReasonCodes.REQUEST_TOO_LATE, () -> ask(shift, anna));
        clock.now = NOW.plus(Duration.ofMinutes(45));
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    @Test
    void anExpiredHoldDoesntCountEvenBeforeTheJobHasRun() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        later(Duration.ofHours(12));

        assertEquals(State.EXPIRED, requestService.get(carer(anna), held.id()).state());
        assertRefused(ConflictReasonCodes.REQUEST_EXPIRED,
                () -> requestService.confirm(MANAGER, held.id(), held.attempt()));
        assertTrue(requestService.options(carer(ben), shift).canRequest());
        assertThrows(DomainForbiddenException.class, () -> bookingService.getBooking(carer(anna), shift));
        assertEquals(0, bookingService.getBookings(carer(anna), null, false, null, 0, 20).totalElements());
        assertEquals(State.WAITING, ask(shift, ben).state());
        assertEquals(State.EXPIRED, request(held).getState());
    }

    @Test
    void theJobEndsOverdueHoldsAndReopensTheShift() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        later(Duration.ofHours(12).minusSeconds(1));
        upkeep.run();
        assertEquals(State.WAITING, request(held).getState());

        later(Duration.ofSeconds(1));
        upkeep.run();
        assertEquals(State.EXPIRED, request(held).getState());
        assertEquals(TimeState.RELEASING, request(held).getTimeState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(List.of(false, true), openMarks());
    }

    @Test
    void oneRequestAtATimeUnlessTheOrganisationAllowsMore() {
        UUID first = shift();
        ShiftRequestTicket held = hold(first, anna);
        UUID second = shift(NOW.plus(Duration.ofDays(5)));
        assertRefused(ConflictReasonCodes.REQUEST_LIMIT_REACHED, () -> ask(second, anna));

        carersMayWaitFor(2);
        assertEquals(State.WAITING, ask(second, anna).state());
        UUID third = shift(NOW.plus(Duration.ofDays(7)));
        assertRefused(ConflictReasonCodes.REQUEST_LIMIT_REACHED, () -> ask(third, anna));

        requestService.confirm(MANAGER, held.id(), held.attempt());
        assertEquals(State.WAITING, ask(third, anna).state(), "A booked shift doesn't count");
    }

    @Test
    void askingTwiceNeverMakesASecondRequest() {
        UUID shift = shift();
        ShiftRequestTicket first = requestService.create(carer(anna), shift, anna, 0, "key-1");
        later(Duration.ofSeconds(50));
        ShiftRequestTicket second = requestService.create(carer(anna), shift, anna, 0, "key-1");
        ShiftRequestTicket withoutKey = ask(shift, anna);

        assertEquals(first.id(), second.id());
        assertEquals(first.id(), withoutKey.id());
        assertEquals(first.assignmentToken(), second.assignmentToken());
        assertEquals(1, requests.count());
        assertEquals(NOW.plusSeconds(50), request(first).getReservingSince(),
                "Trying the block again must also restart the time the repair job waits");

        UUID other = shift(NOW.plus(Duration.ofDays(5)));
        assertThrows(DomainConflictException.class,
                () -> requestService.create(carer(anna), other, anna, 0, "key-1"));
        assertThrows(DomainConflictException.class,
                () -> requestService.create(carer(ben), shift, ben, 0, "key-1"));
    }

    @Test
    void aNewKeyForAWaitingRequestBelongsToThatRequest() {
        UUID shift = shift();
        ShiftRequestTicket asked = requestService.create(carer(anna), shift, anna, 0, "key-1");
        assertEquals(asked.id(), requestService.create(carer(anna), shift, anna, 0, "key-2").id());
        assertEquals(asked.id(), requestService.create(carer(anna), shift, anna, 0, "key-2").id());
        assertRefused(ConflictReasonCodes.SHIFT_TERMS_CHANGED,
                () -> requestService.create(carer(anna), shift, anna, 1, "key-4"));
        requestService.reserve(carer(anna), asked.id(), asked.attempt());
        requestService.end(carer(anna), asked.id(), Ending.WITHDRAWN, null, null);
        requestService.released(carer(anna), asked.id(), asked.attempt());

        ShiftRequestTicket late = requestService.create(carer(anna), shift, anna, 0, "key-2");
        assertEquals(asked.id(), late.id(), "A late repeat must not take the shift again");
        assertEquals(State.WITHDRAWN, late.state());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());

        UUID other = shift(NOW.plus(Duration.ofDays(5)));
        assertThrows(DomainConflictException.class,
                () -> requestService.create(carer(anna), other, anna, 0, "key-2"));
        assertThrows(DomainConflictException.class,
                () -> requestService.create(carer(anna), shift, anna, 1, "key-2"));
        bookingService.bookCarer(MANAGER, other, ben, "key-3");
        assertThrows(DomainConflictException.class,
                () -> requestService.create(carer(anna), shift, anna, 0, "key-3"));
    }

    @Test
    void repeatingAnEndedRequestReportsHowItEnded() {
        UUID shift = shift();
        ShiftRequestTicket asked = requestService.create(carer(anna), shift, anna, 0, "key-1");
        requestService.end(carer(anna), asked.id(), Ending.NOT_AVAILABLE, 1, null);
        assertEquals(State.CLOSED, requestService.create(carer(anna), shift, anna, 0, "key-1").state());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
    }

    @Test
    void anInterruptedTakeIsUndoneBeforeItsBlockIsReleased() {
        UUID shift = shift();
        ShiftRequestTicket asked = ask(shift, anna);
        later(Duration.ofSeconds(59));
        assertEquals(0, requestService.unfinished(REPAIR_JOB, 0, 100).totalElements());
        assertEquals(State.WAITING, requestService.repair(REPAIR_JOB, asked.id(), 1).state(), "Too early: no change");

        later(Duration.ofSeconds(1));
        ShiftRequestTicket stuck = requestService.unfinished(REPAIR_JOB, 0, 100).content().getFirst();
        assertEquals(TimeState.RESERVING, stuck.timeState());
        ShiftRequestTicket repaired = requestService.repair(REPAIR_JOB, stuck.id(), stuck.attempt());

        assertEquals(State.CLOSED, repaired.state());
        assertEquals(CloseReason.INTERRUPTED, request(asked).getCloseReason());
        assertEquals(TimeState.RELEASING, repaired.timeState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        // The slow call finishes after all: too late to count
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.reserve(carer(anna), asked.id(), asked.attempt()));
        // Two copies of the job
        requestService.repair(REPAIR_JOB, stuck.id(), stuck.attempt());
        requestService.released(REPAIR_JOB, stuck.id(), stuck.attempt());
        requestService.released(REPAIR_JOB, stuck.id(), stuck.attempt());

        assertEquals(0, requestService.unfinished(REPAIR_JOB, 0, 100).totalElements());
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    @Test
    void timeIsNotReleasedWhileABlockMayStillArrive() {
        ShiftRequestTicket asked = ask(shift(), anna);
        later(Duration.ofSeconds(5));
        ShiftRequestTicket withdrawn = requestService.end(carer(anna), asked.id(), Ending.WITHDRAWN, null, null);

        assertTrue(withdrawn.blockMayStillArrive());
        assertEquals(NOW.plusSeconds(60), withdrawn.releaseNotBefore());
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                () -> requestService.released(carer(anna), asked.id(), asked.attempt()));
        later(Duration.ofSeconds(54));
        assertEquals(0, requestService.unfinished(REPAIR_JOB, 0, 100).totalElements());
        later(Duration.ofSeconds(1));
        assertEquals(1, requestService.unfinished(REPAIR_JOB, 0, 100).totalElements());
        assertEquals(TimeState.RELEASED,
                requestService.released(REPAIR_JOB, asked.id(), asked.attempt()).timeState());
    }

    @Test
    void aCarerWhoIsNoLongerEligibleLosesTheHold() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        requestService.end(MANAGER, held.id(), Ending.NOT_ELIGIBLE, held.attempt(), null);
        assertEquals(CloseReason.NOT_ELIGIBLE, request(held).getCloseReason());
        assertEquals(TimeState.RELEASING, request(held).getTimeState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
    }

    @Test
    void aHomeCanTurnRequestsOffWhileAWaitingCarerCanStillBeAnswered() {
        ShiftRequestTicket held = hold(shift(), anna);
        homeUses(ShiftSettings.Way.OFF);
        UUID other = shift(NOW.plus(Duration.ofDays(5)));
        assertRefused(ConflictReasonCodes.REQUESTS_OFF, () -> ask(other, ben));
        assertEquals(State.ACCEPTED, requestService.confirm(MANAGER, held.id(), held.attempt()).state());
    }

    @Test
    void changedSettingsDontChangeARunningRequest() {
        ShiftRequestTicket held = hold(shift(), anna);
        var update = new com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest();
        update.setHoldMinutes(15);
        settingsService.update(MANAGER, HOME, update);
        assertEquals(held.deadline(), request(held).getDeadline());
        assertEquals(NOW.plus(Duration.ofMinutes(15)), ask(shift(NOW.plus(Duration.ofDays(5))), ben).deadline());
    }

    @Test
    void repeatedReserveAfterManagerAcceptedReturnsAcceptedTicket() {
        ShiftRequestTicket held = hold(shift(), anna);
        requestService.confirm(MANAGER, held.id(), held.attempt());

        ShiftRequestTicket repeated = requestService.reserve(carer(anna), held.id(), held.attempt());

        assertEquals(State.ACCEPTED, repeated.state());
        assertEquals(TimeState.RESERVED, repeated.timeState());
        assertEquals(held.attempt(), repeated.attempt());
    }
}
