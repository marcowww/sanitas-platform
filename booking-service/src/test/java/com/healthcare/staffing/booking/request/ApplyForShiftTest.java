package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest.CloseReason;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftRequest.TimeState;
import com.healthcare.staffing.booking.domain.ShiftRequest.Way;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The apply way: several carers wait without their time being reserved, and the manager picks one. */
class ApplyForShiftTest extends ShiftRequestTestBase {

    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();
    private final UUID cleo = UUID.randomUUID();

    @BeforeEach
    void applyWay() {
        homeUses(ShiftSettings.Way.APPLY);
    }

    @Test
    void theManagerPicksOneOfSeveralCarers() {
        UUID shift = shift();
        ShiftRequestTicket first = ask(shift, anna);
        ShiftRequestTicket second = ask(shift, ben);
        ShiftRequestTicket third = ask(shift, cleo);
        assertEquals(TimeState.NONE, first.timeState());
        assertNull(first.assignmentToken());
        assertEquals(NOW.plus(Duration.ofHours(48)), first.deadline());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(List.of(), openMarks(), "Other carers can still apply, so the shift stays in their lists");

        ShiftRequestTicket chosen = requestService.choose(MANAGER, second.id());
        assertEquals(State.CHOSEN, chosen.state());
        assertEquals(Booking.BookingStatus.HELD, booking(shift).getStatus());
        assertEquals(State.WAITING, request(first).getState());
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, () -> requestService.choose(ADMIN, first.id()));
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(carer(ben), second.id(), Ending.WITHDRAWN, null, null));

        requestService.confirm(MANAGER, second.id(), chosen.attempt());
        assertEquals(ben, booking(shift).getAssignedCarerId());
        assertEquals(chosen.assignmentToken(), booking(shift).getAssignmentToken());
        assertEquals(CloseReason.OTHER_CARER_CHOSEN, request(first).getCloseReason());
        assertEquals(CloseReason.OTHER_CARER_CHOSEN, request(third).getCloseReason());
        assertEquals(State.ACCEPTED, requestService.choose(MANAGER, second.id()).state());
    }

    @Test
    void nobodyElseLosesTheirPlaceWhenTheChosenCarerIsBusy() {
        UUID shift = shift();
        ShiftRequestTicket first = ask(shift, anna);
        ShiftRequestTicket second = ask(shift, ben);
        ShiftRequestTicket chosen = requestService.choose(MANAGER, first.id());

        // The manager is the one waiting for the answer here, not the carer
        for (Ending ending : List.of(Ending.NOT_AVAILABLE, Ending.NOT_ELIGIBLE)) {
            assertThrows(DomainForbiddenException.class,
                    () -> requestService.end(carer(anna), first.id(), ending, chosen.attempt(), null));
        }
        requestService.end(MANAGER, first.id(), Ending.NOT_AVAILABLE, chosen.attempt(), null);

        assertEquals(CloseReason.NOT_AVAILABLE, request(first).getCloseReason());
        assertEquals(State.WAITING, request(second).getState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(State.CHOSEN, requestService.choose(MANAGER, second.id()).state());
    }

    /** Only the chosen carer's request closes, and only for the attempt that found it out. */
    @Test
    void aManagerReportsNotEligibleOnlyForACarerTheyHaveChosen() {
        UUID shift = shift();
        ShiftRequestTicket applied = ask(shift, anna);
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(MANAGER, applied.id(), Ending.NOT_ELIGIBLE, applied.attempt(), null));

        ShiftRequestTicket chosen = requestService.choose(MANAGER, applied.id());
        later(Duration.ofSeconds(61));
        requestService.repair(REPAIR_JOB, applied.id(), chosen.attempt());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(MANAGER, applied.id(), Ending.NOT_ELIGIBLE, chosen.attempt(), null));
        requestService.released(REPAIR_JOB, applied.id(), chosen.attempt());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.end(MANAGER, applied.id(), Ending.NOT_ELIGIBLE, chosen.attempt(), null));
        assertEquals(State.WAITING, request(applied).getState());

        ShiftRequestTicket again = requestService.choose(MANAGER, applied.id());
        requestService.end(MANAGER, applied.id(), Ending.NOT_ELIGIBLE, again.attempt(), null);
        assertEquals(CloseReason.NOT_ELIGIBLE, request(applied).getCloseReason());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
    }

    @Test
    void anInterruptedChoiceGoesBackToWaitingAndCanBeRepeated() {
        UUID shift = shift();
        ShiftRequestTicket applied = ask(shift, anna);
        ShiftRequestTicket other = ask(shift, ben);
        ShiftRequestTicket chosen = requestService.choose(MANAGER, applied.id());
        later(Duration.ofSeconds(61));

        ShiftRequestTicket repaired = requestService.repair(REPAIR_JOB, applied.id(), chosen.attempt());
        assertEquals(State.WAITING, repaired.state());
        assertEquals(TimeState.RELEASING, repaired.timeState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        // The slow call finishes after all: its block is about to go, so it can't book the carer
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                () -> requestService.confirm(MANAGER, applied.id(), chosen.attempt()));
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, () -> requestService.choose(MANAGER, applied.id()));

        requestService.released(REPAIR_JOB, applied.id(), chosen.attempt());
        ShiftRequestTicket again = requestService.choose(MANAGER, applied.id());
        assertEquals(chosen.attempt() + 1, again.attempt());
        assertNotEquals(chosen.assignmentToken(), again.assignmentToken());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.confirm(MANAGER, applied.id(), chosen.attempt()));
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.released(REPAIR_JOB, applied.id(), chosen.attempt()));
        requestService.confirm(MANAGER, applied.id(), again.attempt());
        assertEquals(anna, booking(shift).getAssignedCarerId());
        assertEquals(State.CLOSED, request(other).getState());
    }

    @Test
    void choosingAgainWhileItRunsContinuesTheSameAttempt() {
        ShiftRequestTicket applied = ask(shift(), anna);
        ShiftRequestTicket chosen = requestService.choose(MANAGER, applied.id());
        later(Duration.ofSeconds(50));
        ShiftRequestTicket again = requestService.choose(MANAGER, applied.id());
        assertEquals(chosen.assignmentToken(), again.assignmentToken());
        later(Duration.ofSeconds(50));
        assertEquals(State.CHOSEN, requestService.repair(REPAIR_JOB, applied.id(), chosen.attempt()).state(),
                "The second try started the 60 seconds again");
    }

    /** Only the manager's side is blocking time here, so the carer's repeat must not delay its repair. */
    @Test
    void aCarerWhoAsksAgainDoesntKeepAnInterruptedChoiceAlive() {
        UUID shift = shift();
        ShiftRequestTicket applied = requestService.create(carer(anna), shift, anna, 0, "key-1");
        ShiftRequestTicket chosen = requestService.choose(MANAGER, applied.id());
        later(Duration.ofSeconds(50));
        assertEquals(State.CHOSEN, requestService.create(carer(anna), shift, anna, 0, "key-1").state());
        assertEquals(State.CHOSEN, ask(shift, anna).state());
        assertEquals(NOW, request(applied).getReservingSince());

        later(Duration.ofSeconds(10));
        assertEquals(State.WAITING, requestService.repair(REPAIR_JOB, applied.id(), chosen.attempt()).state());
    }

    @Test
    void anInterruptedChoiceExpiresWhenItsDeadlineHasPassed() {
        UUID shift = shift();
        ShiftRequestTicket applied = ask(shift, anna);
        later(Duration.ofHours(48).minusSeconds(1));
        ShiftRequestTicket chosen = requestService.choose(MANAGER, applied.id());
        later(Duration.ofSeconds(2));
        upkeep.run();
        assertEquals(State.CHOSEN, request(applied).getState(), "The manager chose in time");
        later(Duration.ofSeconds(60));

        assertEquals(State.EXPIRED, requestService.repair(REPAIR_JOB, applied.id(), chosen.attempt()).state());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
    }

    @Test
    void aShiftTakesALimitedNumberOfApplicants() {
        UpdateShiftSettingsRequest two = new UpdateShiftSettingsRequest();
        two.setWay(ShiftSettings.Way.APPLY);
        two.setMaxApplicantsPerShift(2);
        two.setVersion(settingsService.get(MANAGER, HOME).version());
        settingsService.update(MANAGER, HOME, two);
        UUID shift = shift();
        ShiftRequestTicket first = ask(shift, anna);
        ask(shift, ben);
        assertRefused(ConflictReasonCodes.APPLICANT_LIMIT_REACHED, () -> ask(shift, cleo));

        requestService.end(carer(anna), first.id(), Ending.WITHDRAWN, null, null);
        assertEquals(State.WAITING, ask(shift, cleo).state());
    }

    @Test
    void aShiftKeepsItsWayWhileCarersWait() {
        UUID busy = shift();
        ask(busy, anna);
        homeUses(ShiftSettings.Way.HOLD);

        assertEquals(Way.APPLY, ask(busy, ben).way());
        assertEquals(Way.HOLD, ask(shift(NOW.plus(Duration.ofDays(5))), cleo).way());
    }

    @Test
    void onlyAnApplicationCanBeChosen() {
        homeUses(ShiftSettings.Way.HOLD);
        ShiftRequestTicket held = hold(shift(), anna);
        assertThrows(DomainValidationException.class, () -> requestService.choose(MANAGER, held.id()));
    }

    /** An application doesn't touch the shift itself, so the version is raised on purpose. */
    @Test
    void everyCommandRaisesTheShiftsVersion() {
        UUID shift = shift();
        long before = booking(shift).getVersion();
        ShiftRequestTicket applied = ask(shift, anna);
        long asked = booking(shift).getVersion();
        requestService.end(carer(anna), applied.id(), Ending.WITHDRAWN, null, null);
        long withdrawn = booking(shift).getVersion();
        invite(UUID.randomUUID(), shift, ben, false);
        long invited = booking(shift).getVersion();
        invite(UUID.randomUUID(), shift, cleo, false);
        long invitedTwice = booking(shift).getVersion();
        assertEquals(List.of(true, true, true, true), List.of(
                asked > before, withdrawn > asked, invited > withdrawn, invitedTwice > invited));
    }
}
