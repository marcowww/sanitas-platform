package com.healthcare.staffing.booking.request;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.ShiftRequest.State;
import com.healthcare.staffing.booking.domain.ShiftRequest.Way;
import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.ShiftRequestOptions;
import com.healthcare.staffing.booking.dto.ShiftRequestResponse;
import com.healthcare.staffing.booking.dto.ShiftRequestTicket;
import com.healthcare.staffing.booking.dto.ShiftSettingsResponse;
import com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest;
import com.healthcare.staffing.booking.repository.ShiftRequestCarerRepository;
import com.healthcare.staffing.booking.service.ShiftGate;
import com.healthcare.staffing.booking.service.ShiftRequestService;
import com.healthcare.staffing.booking.service.ShiftRequestService.Ending;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Who may see and do what, the settings, the switch, and the database's own limits. */
class ShiftRequestAccessTest extends ShiftRequestTestBase {

    private static final SanitasPrincipal FOREIGN_ADMIN =
            principal("foreign-admin", SanitasJwtClaims.ROLE_ORG_ADMIN, OTHER_ORG, null);

    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();

    @Autowired ShiftGate gate;
    @Autowired ShiftRequestCarerRepository carers;
    @Autowired PlatformTransactionManager transactionManager;

    private static void assertForbidden(Executable... commands) {
        for (Executable command : commands) {
            assertThrows(DomainForbiddenException.class, command);
        }
    }

    @Test
    void onlyTheRightPeopleCanAct() {
        UUID shift = shift();
        SanitasPrincipal foreignAnna = principal("foreign", SanitasJwtClaims.ROLE_CARER, OTHER_ORG, anna);
        assertForbidden(
                () -> requestService.create(carer(ben), shift, anna, 0, null),
                () -> requestService.create(MANAGER, shift, anna, 0, null),
                () -> requestService.create(foreignAnna, shift, anna, 0, null));

        ShiftRequestTicket asked = ask(shift, anna);
        UUID id = asked.id();
        assertForbidden(
                () -> requestService.reserve(carer(ben), id, 1),
                () -> requestService.reserve(foreignAnna, id, 1),
                () -> requestService.confirm(carer(anna), id, 1),
                () -> requestService.confirm(OTHER_HOMES_MANAGER, id, 1),
                () -> requestService.confirm(FOREIGN_ADMIN, id, 1),
                () -> requestService.choose(OTHER_HOMES_MANAGER, id),
                () -> requestService.end(carer(ben), id, Ending.WITHDRAWN, null, null),
                () -> requestService.end(MANAGER, id, Ending.WITHDRAWN, null, null),
                () -> requestService.end(carer(anna), id, Ending.DECLINED, null, null),
                () -> requestService.end(OTHER_HOMES_MANAGER, id, Ending.DECLINED, null, null),
                () -> requestService.released(carer(ben), id, 1),
                () -> requestService.released(OTHER_HOMES_MANAGER, id, 1),
                () -> requestService.repair(MANAGER, id, 1),
                () -> requestService.unfinished(ADMIN, 0, 10),
                () -> requestService.get(carer(ben), id),
                () -> requestService.get(OTHER_HOMES_MANAGER, id),
                () -> requestService.get(FOREIGN_ADMIN, id));
        assertEquals(State.WAITING, request(asked).getState());
    }

    @Test
    void onlyTheRightCallersCanLockForAnInvitation() {
        UUID shift = shift();
        assertForbidden(
                () -> lockService.lock(OTHER_HOMES_MANAGER, UUID.randomUUID(), shift, ben, NOW.plusSeconds(60), 0L, false),
                () -> lockService.lock(FOREIGN_ADMIN, UUID.randomUUID(), shift, ben, NOW.plusSeconds(60), 0L, false),
                () -> lockService.lock(carer(ben), UUID.randomUUID(), shift, ben, NOW.plusSeconds(60), 0L, false),
                () -> lockService.release(MANAGER, UUID.randomUUID(), shift, ben));
        assertThrows(DomainValidationException.class, () -> lockService.lock(
                MANAGER, UUID.randomUUID(), shift, ben, NOW.plusSeconds(60), null, false));
        assertThrows(DomainValidationException.class, () -> lockService.lock(
                INVITATION_SERVICE, UUID.randomUUID(), shift, ben, NOW.plusSeconds(60), null, true));
        assertEquals(0, locks.count());
    }

    @Test
    void carersSeeClosedShiftsOnlyForTheirOwnRequestOrInvitation() {
        UUID open = shift();
        UUID held = shift(NOW.plus(Duration.ofDays(4)));
        UUID invited = shift(NOW.plus(Duration.ofDays(5)));
        hold(held, anna);
        invite(UUID.randomUUID(), invited, ben, false);

        assertEquals(Set.of(open, held), visible(anna));
        assertEquals(Set.of(open, invited), visible(ben));
        assertEquals(Set.of(open), visible(UUID.randomUUID()));

        assertEquals(Booking.BookingStatus.HELD, bookingService.getBooking(carer(anna), held).getStatus());
        assertEquals(invited, bookingService.getBooking(carer(ben), invited).getId());
        assertForbidden(
                () -> bookingService.getBooking(carer(ben), held),
                () -> bookingService.getBooking(carer(anna), invited));
        assertEquals(3, bookingService.getBookings(MANAGER, null, false, null, 0, 20).totalElements());
    }

    private Set<UUID> visible(UUID carerId) {
        return bookingService.getBookings(carer(carerId), null, false, null, 0, 20).content().stream()
                .map(BookingResponse::id).collect(Collectors.toSet());
    }

    @Test
    void theListShowsEachPersonTheirOwn() {
        homeUses(ShiftSettings.Way.APPLY);
        UUID shift = shift();
        ShiftRequestTicket annas = ask(shift, anna);
        ShiftRequestTicket bens = ask(shift, ben);
        requestService.end(MANAGER, bens.id(), Ending.DECLINED, null, "Sorry");

        assertEquals(List.of(annas.id()), ids(carer(anna), null));
        assertEquals(2, ids(MANAGER, null).size());
        assertEquals(List.of(), ids(OTHER_HOMES_MANAGER, null));
        assertEquals(List.of(), ids(FOREIGN_ADMIN, null));
        assertEquals(List.of(annas.id()), ids(ADMIN, State.WAITING));
        assertEquals(List.of(bens.id()), ids(ADMIN, State.DECLINED));

        ShiftRequestResponse seenByBen = requestService.get(carer(ben), bens.id());
        assertEquals("Sorry", seenByBen.declineReason());
        assertNull(seenByBen.endedBy(), "Carers don't get a manager's user ID");

        later(Duration.ofHours(48));
        assertEquals(List.of(), ids(ADMIN, State.WAITING));
        assertEquals(List.of(annas.id()), ids(ADMIN, State.EXPIRED));
    }

    private List<UUID> ids(SanitasPrincipal principal, State state) {
        return requestService.list(principal, null, null, state, 0, 20).content().stream()
                .map(ShiftRequestResponse::id).toList();
    }

    @Test
    void theOptionsSayWhatTakingAShiftMeansOrWhyNot() {
        UUID shift = shift();
        ShiftRequestOptions options = requestService.options(carer(anna), shift);
        assertEquals(new ShiftRequestOptions(
                shift, true, null, Way.HOLD, NOW.plus(Duration.ofHours(12)), 0, null), options);

        ShiftRequestTicket asked = ask(shift, anna);
        assertEquals(asked.id(), requestService.options(carer(anna), shift).ownRequestId());
        assertEquals(ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW,
                requestService.options(carer(ben), shift).reasonCode());

        UUID invited = shift(NOW.plus(Duration.ofDays(5)));
        invite(UUID.randomUUID(), invited, anna, false);
        assertEquals(ConflictReasonCodes.SHIFT_NOT_AVAILABLE_NOW,
                requestService.options(carer(ben), invited).reasonCode(), "Not that someone was invited");
    }

    @Test
    void nothingCanBeTakenWhileTheFeatureIsSwitchedOff() {
        UUID shift = shift();
        ShiftRequestTicket earlier = hold(shift(NOW.plus(Duration.ofDays(5))), ben);
        ShiftRequestService switchedOff = new ShiftRequestService(
                gate, bookings, requests, carers, idempotencyRecords, settingsService, kafka, false);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        assertRefused(ConflictReasonCodes.REQUESTS_OFF, () -> transaction.executeWithoutResult(
                status -> switchedOff.create(carer(anna), shift, anna, 0, null)));
        change(shift, updates -> updates.setLocation("Leeds"));
        assertRefused(ConflictReasonCodes.REQUESTS_OFF, () -> transaction.executeWithoutResult(
                status -> switchedOff.create(carer(anna), shift, anna, 0, null)));
        assertEquals(ConflictReasonCodes.REQUESTS_OFF, switchedOff.options(carer(anna), shift).reasonCode());
        assertEquals(Booking.BookingStatus.OPEN, booking(shift).getStatus());

        transaction.executeWithoutResult(status -> switchedOff.confirm(MANAGER, earlier.id(), 1));
        assertEquals(State.ACCEPTED, request(earlier).getState(), "Waiting carers can still be answered");
    }

    // Settings

    @Test
    void aHomeInheritsWhatItDoesntSet() {
        UpdateShiftSettingsRequest organisation = new UpdateShiftSettingsRequest();
        organisation.setHoldMinutes(240);
        organisation.setMaxWaitingPerCarer(3);
        settingsService.update(ADMIN, null, organisation);
        UpdateShiftSettingsRequest home = new UpdateShiftSettingsRequest();
        home.setWay(ShiftSettings.Way.APPLY);
        ShiftSettingsResponse saved = settingsService.update(MANAGER, HOME, home);

        assertEquals(ShiftSettings.Way.APPLY, saved.effective().way());
        assertEquals(240, saved.effective().holdMinutes());
        assertEquals(3, saved.effective().maxWaitingPerCarer());
        assertEquals(15, saved.effective().latestMinutesBeforeStart());
        assertNull(saved.own().holdMinutes());
        assertEquals(ShiftSettings.Way.HOLD, saved.inherited().way());
        assertEquals("manager", saved.updatedBy());
        assertEquals(ShiftSettings.Way.HOLD, settingsService.effective(ORG, OTHER_HOME).way());
        assertEquals(720, settingsService.effective(OTHER_ORG, HOME).holdMinutes());
    }

    @Test
    void theSecondOfTwoPeopleWhoSaveSettingsIsTold() {
        UpdateShiftSettingsRequest first = new UpdateShiftSettingsRequest();
        first.setHoldMinutes(60);
        Long version = settingsService.update(MANAGER, HOME, first).version();
        assertThrows(DomainConflictException.class, () -> settingsService.update(ADMIN, HOME, first));

        first.setVersion(version);
        first.setHoldMinutes(90);
        settingsService.update(ADMIN, HOME, first);
        assertThrows(DomainConflictException.class, () -> settingsService.update(MANAGER, HOME, first));
        assertEquals(90, settingsService.effective(ORG, HOME).holdMinutes());
    }

    @Test
    void managersChangeOnlyTheirOwnHomes() {
        UpdateShiftSettingsRequest update = new UpdateShiftSettingsRequest();
        assertForbidden(
                () -> settingsService.update(MANAGER, null, update),
                () -> settingsService.update(MANAGER, OTHER_HOME, update),
                () -> settingsService.get(MANAGER, OTHER_HOME),
                () -> settingsService.update(carer(anna), HOME, update),
                () -> settingsService.get(carer(anna), null));
        assertThrows(DomainValidationException.class, () -> settingsService.update(ADMIN, ORG, update));
        update.setMaxWaitingPerCarer(5);
        assertThrows(DomainValidationException.class, () -> settingsService.update(MANAGER, HOME, update));
    }

    // What the database refuses by itself

    @Test
    void theDatabaseRefusesImpossibleStates() {
        UUID shift = shift();
        ShiftRequestTicket asked = ask(shift, anna);
        for (String impossible : List.of(
                "UPDATE bookings SET assigned_carer_id = id",
                "UPDATE shift_requests SET state = 'CHOSEN'",
                "UPDATE shift_requests SET state = 'ACCEPTED', ended_at = created_at",
                "UPDATE shift_requests SET state = 'WITHDRAWN'",
                "UPDATE shift_requests SET state = 'CLOSED', ended_at = created_at",
                "UPDATE shift_requests SET decline_reason = 'x'",
                "UPDATE shift_requests SET time_state = 'RELEASING'",
                "UPDATE shift_requests SET deadline = end_time",
                "INSERT INTO shift_settings (organisation_id, scope_id, hold_minutes, updated_by, updated_at, version)"
                        + " SELECT organisation_id, facility_id, 5, 'x', created_at, 0 FROM shift_requests",
                "INSERT INTO shift_settings (organisation_id, scope_id, max_waiting_per_carer, updated_by, updated_at, version)"
                        + " SELECT organisation_id, facility_id, 2, 'x', created_at, 0 FROM shift_requests")) {
            assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(impossible), impossible);
        }
        assertEquals(State.WAITING, request(asked).getState());
    }
}
