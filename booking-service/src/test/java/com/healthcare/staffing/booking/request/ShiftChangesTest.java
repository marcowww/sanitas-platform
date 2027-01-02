package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest.CloseReason;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftRequest.TimeState;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Changing, cancelling, booking and inviting while carers wait, and what the lists of open shifts hear. */
class ShiftChangesTest extends ShiftRequestTestBase {

    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();
    private final UUID cleo = UUID.randomUUID();

    static Stream<Consumer<BookingUpdates>> changedTerms() {
        return Stream.of(
                u -> u.setStartTime(NOW.plus(Duration.ofDays(3)).minusSeconds(3600)),
                u -> u.setEndTime(NOW.plus(Duration.ofDays(3)).plus(Duration.ofHours(9))),
                u -> u.setLocation("Leeds"),
                u -> u.setGrade("HCA"),
                u -> u.setShift("NIGHT"),
                u -> u.setRequiredQualifications(List.of("BLS", "ICU")),
                u -> u.setHourlyRate(new BigDecimal("19.99")));
    }

    @ParameterizedTest
    @MethodSource("changedTerms")
    void changedTermsCloseTheRequestAndReopenTheShift(Consumer<BookingUpdates> change) {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        change(shift, change);

        assertEquals(CloseReason.TERMS_CHANGED, request(held).getCloseReason());
        assertEquals(TimeState.RELEASING, request(held).getTimeState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(1, booking(shift).getTermsVersion());
        assertRefused(ConflictReasonCodes.REQUEST_NOT_WAITING,
                () -> requestService.confirm(MANAGER, held.id(), held.attempt()));
    }

    @Test
    void notesAndHigherPayKeepTheHold() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        change(shift, u -> u.setSpecialRequirements("Ring the side door"));
        change(shift, u -> u.setHourlyRate(new BigDecimal("21.00")));

        assertEquals(State.WAITING, request(held).getState());
        assertEquals(Booking.BookingStatus.HELD, booking(shift).getStatus());
        assertEquals(0, booking(shift).getTermsVersion());
        assertEquals(new BigDecimal("20.00"), request(held).getHourlyRate(), "As it was when the carer asked");
    }

    @Test
    void aCarerCantAskForTermsTheyNeverSaw() {
        UUID shift = shift();
        change(shift, u -> u.setLocation("Leeds"));
        assertRefused(ConflictReasonCodes.SHIFT_TERMS_CHANGED,
                () -> requestService.create(carer(anna), shift, anna, 0, null));
    }

    @Test
    void cancellingAHeldShiftClosesTheRequest() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        bookingService.cancelBooking(MANAGER, shift, "Ward closed");
        assertEquals(Booking.BookingStatus.CANCELLED, booking(shift).getStatus());
        assertEquals(CloseReason.SHIFT_CANCELLED, request(held).getCloseReason());
        assertRefused(ConflictReasonCodes.SHIFT_NOT_OPEN, () -> ask(shift, ben));
    }

    @Test
    void nobodyIsBookedPastWaitingCarers() {
        homeUses(ShiftSettings.Way.APPLY);
        UUID applied = shift();
        ask(applied, anna);
        assertRefused(ConflictReasonCodes.CARERS_WAITING, () -> bookingService.bookCarer(MANAGER, applied, ben));
        assertRefused(ConflictReasonCodes.SHIFT_NOT_OPEN, () -> bookingService.bookCarer(carer(ben), applied, ben));

        homeUses(ShiftSettings.Way.HOLD);
        UUID held = shift(NOW.plus(Duration.ofDays(5)));
        hold(held, ben);
        assertRefused(ConflictReasonCodes.CARERS_WAITING, () -> bookingService.bookCarer(MANAGER, held, cleo));
    }

    @Test
    void anOverdueHoldDoesntStopADirectBooking() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        later(Duration.ofHours(12));
        bookingService.bookCarer(MANAGER, shift, ben);
        assertEquals(ben, booking(shift).getAssignedCarerId());
        assertEquals(State.EXPIRED, request(held).getState());
    }

    // Invitations

    @Test
    void invitationsAndRequestsNeverWaitTogether() {
        UUID shift = shift();
        UUID firstInvitation = UUID.randomUUID();
        UUID secondInvitation = UUID.randomUUID();
        invite(firstInvitation, shift, ben, false);
        invite(firstInvitation, shift, ben, false);
        invite(secondInvitation, shift, cleo, false);
        assertRefused(ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW, () -> ask(shift, anna));
        assertEquals(List.of(false), openMarks());

        lockService.release(INVITATION_SERVICE, firstInvitation, shift, ben);
        assertRefused(ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW, () -> ask(shift, anna));
        lockService.release(INVITATION_SERVICE, secondInvitation, shift, cleo);
        lockService.release(INVITATION_SERVICE, secondInvitation, shift, cleo);
        assertEquals(List.of(false, true), openMarks());

        hold(shift, anna);
        assertRefused(ConflictReasonCodes.CARERS_WAITING, () -> invite(UUID.randomUUID(), shift, ben, false));
    }

    @Test
    void aManagerCanDeclineTheWaitingCarersAndInviteInOneStep() {
        UUID shift = shift();
        ShiftRequestTicket asked = ask(shift, anna);
        assertRefused(ConflictReasonCodes.TRY_AGAIN_SHORTLY, () -> invite(UUID.randomUUID(), shift, ben, true));
        requestService.reserve(carer(anna), asked.id(), asked.attempt());

        UUID invitation = UUID.randomUUID();
        invite(invitation, shift, ben, true);
        assertEquals(State.DECLINED, request(asked).getState());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertFalse(booking(shift).isOpenToCarers());
        assertEquals(true, requestService.get(MANAGER, asked.id()).declinedToInvite());
        assertEquals(null, requestService.get(carer(anna), asked.id()).declinedToInvite(),
                "A carer is never told that someone else was invited");

        // Declined only to invite someone: they can ask again once the invitation has ended
        lockService.release(INVITATION_SERVICE, invitation, shift, ben);
        requestService.released(MANAGER, asked.id(), asked.attempt());
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    @Test
    void aLockThatArrivesAfterItsReleaseDoesNothing() {
        UUID shift = shift();
        UUID invitation = UUID.randomUUID();
        lockService.release(INVITATION_SERVICE, invitation, shift, ben);
        assertRefused(ConflictReasonCodes.INVITATION_NOT_PENDING, () -> invite(invitation, shift, ben, false));
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    @Test
    void aLockNeedsTheTermsThatWereChecked() {
        UUID shift = shift();
        change(shift, u -> u.setLocation("Leeds"));
        assertRefused(ConflictReasonCodes.SHIFT_TERMS_CHANGED, () -> lockService.lock(
                MANAGER, UUID.randomUUID(), shift, ben, NOW.plusSeconds(600), 0L, false));
        // An invitation from before locks existed: invitation-service asks by itself
        lockService.lock(INVITATION_SERVICE, UUID.randomUUID(), shift, ben, NOW.plusSeconds(600), null, false);
        assertFalse(booking(shift).isOpenToCarers());
    }

    @Test
    void anInvitationThatRanOutReopensTheShiftWithoutARelease() {
        UUID shift = shift();
        invite(UUID.randomUUID(), shift, ben, false);
        later(Duration.ofHours(24));
        upkeep.run();
        assertEquals(List.of(false, true), openMarks());
        long shown = ((BookingOpenToCarersChanged) events.getLast()).getAggregateVersion();
        long hidden = ((BookingOpenToCarersChanged) events.getFirst()).getAggregateVersion();
        assertTrue(shown > hidden, "Consumers ignore an older version");
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    @Test
    void anInvitedCarerCanBeBookedAndTheShiftReopensWhenTheyAreRemoved() {
        UUID shift = shift();
        UUID invitation = UUID.randomUUID();
        invite(invitation, shift, ben, false);
        bookingService.bookCarer(carer(ben), shift, ben);
        lockService.release(INVITATION_SERVICE, invitation, shift, ben);
        assertEquals(List.of(false), openMarks(), "A booked shift isn't open, so there is nothing to tell");

        bookingService.pulloutCarer(MANAGER, shift, ben, "Ill");
        assertEquals(List.of(false, true), openMarks());
    }

    @Test
    void aHeldShiftThatWasBookedShowsAgainAfterTheCarerIsRemoved() {
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        requestService.confirm(MANAGER, held.id(), held.attempt());
        bookingService.pulloutCarer(MANAGER, shift, anna, "Ill", null, held.assignmentToken());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());
        assertEquals(List.of(false, true), openMarks());
        assertEquals(State.WAITING, ask(shift, anna).state());
    }

    // The event about the lists of open shifts

    @Test
    void aMarkThatKafkaDidntGetIsSentAgain() {
        kafkaFails();
        UUID shift = shift();
        ShiftRequestTicket held = hold(shift, anna);
        assertTrue(booking(shift).isOpenMarkUnsent());
        upkeep.run();
        assertTrue(booking(shift).isOpenMarkUnsent());

        kafkaWorks();
        upkeep.run();
        assertEquals(List.of(false), openMarks());
        assertFalse(booking(shift).isOpenMarkUnsent());
        upkeep.run();
        assertEquals(List.of(false), openMarks());

        requestService.end(MANAGER, held.id(), Ending.DECLINED, null, "Confidential words");
        assertEquals(List.of(false, true), openMarks());
        BookingOpenToCarersChanged mark = (BookingOpenToCarersChanged) events.getLast();
        assertEquals("SYSTEM:booking-service", mark.getActorId(), "It must not tell who invited or declined");
        assertTrue(events.stream().noneMatch(event -> event.toString().contains("Confidential")));
    }

    @Test
    void withoutRequestsAndInvitationsNothingNewIsSent() {
        UUID shift = shift();
        bookingService.bookCarer(MANAGER, shift, anna);
        bookingService.pulloutCarer(MANAGER, shift, anna, "Ill");
        change(shift, u -> u.setLocation("Leeds"));
        bookingService.cancelBooking(MANAGER, shift, "Ward closed");
        upkeep.run();
        assertEquals(List.of(), openMarks());
    }
}
