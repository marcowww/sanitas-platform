package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.TimesheetStatus;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.TimesheetEntry;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Worked hours, facility confirmation and the lock they place on a booking (#57 / PF-29). */
class BookingTimesheetServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID FACILITY = UUID.randomUUID();
    private static final UUID CARER = UUID.randomUUID();
    private static final Instant START = Instant.parse("2027-05-01T08:00:00Z");
    private static final Instant END = Instant.parse("2027-05-01T16:00:00Z");
    private static final Instant NOW = Instant.parse("2027-05-01T18:00:00Z");

    private final BookingRepository repository = mock(BookingRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    private BookingService service;
    private Booking booking;

    @BeforeEach
    void setUp() {
        service = serviceAt(NOW);
        booking = new Booking(ORG, FACILITY, "DAY", START, END, "RN", new BigDecimal("35.00"),
                "London", null, List.of("BLS"), "creator");
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER);
        when(repository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(repository.saveAndFlush(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private BookingService serviceAt(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new BookingService(repository, mock(BookingIdempotencyRecordRepository.class), kafka,
                clock, ShiftGates.mocked(repository, clock));
    }

    private static SanitasPrincipal principal(String sub, String role, Map<String, Object> claims) {
        Jwt.Builder jwt = Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(role))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, ORG.toString())
                .issuedAt(NOW)
                .expiresAt(NOW.plusSeconds(300));
        claims.forEach(jwt::claim);
        return SanitasPrincipal.fromJwt(jwt.build());
    }

    private static SanitasPrincipal carer(UUID carerId) {
        return principal("carer-sub", SanitasJwtClaims.ROLE_CARER,
                Map.of(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString()));
    }

    private static SanitasPrincipal manager(String sub, UUID facilityId) {
        return principal(sub, SanitasJwtClaims.ROLE_FACILITY_MANAGER,
                Map.of(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(facilityId.toString())));
    }

    private static TimesheetEntry entry(Instant start, Instant end, Integer breakMinutes) {
        return new TimesheetEntry(start, end, breakMinutes, null);
    }

    @Test
    void carerSubmissionComputesHoursAndCanBeRevised() {
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));

        assertEquals(TimesheetStatus.SUBMITTED, booking.getTimesheetStatus());
        assertEquals(new BigDecimal("7.50"), booking.getWorkedHours());
        assertEquals("carer-sub", booking.getTimesheetSubmittedBy());
        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());

        // 7h50m less 30 minutes = 7h20m, rounded to two places
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START.plusSeconds(600), END, 30));
        assertEquals(new BigDecimal("7.33"), booking.getWorkedHours());
        verifyNoInteractions(kafka);
    }

    @Test
    void onlyTheAssignedCarerOrAManagerOfTheFacilityCanSubmit() {
        assertThrows(DomainForbiddenException.class, () -> service.submitWorkedHours(
                carer(UUID.randomUUID()), booking.getId(), entry(START, END, 0)));
        assertThrows(DomainForbiddenException.class, () -> service.submitWorkedHours(
                manager("other-fm", UUID.randomUUID()), booking.getId(), entry(START, END, 0)));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void submissionRejectsImpossibleValues() {
        List<TimesheetEntry> invalid = List.of(
                entry(END, START, 0),
                entry(START, START, 0),
                entry(START, NOW.plusSeconds(60), 0),
                entry(START.minusSeconds(48 * 3600), END, 0),
                entry(START, END, -1),
                entry(START, END, 480),
                entry(START, END, Integer.MAX_VALUE),
                entry(null, END, 0),
                entry(START, END, null));
        for (TimesheetEntry candidate : invalid) {
            assertThrows(DomainValidationException.class,
                    () -> service.submitWorkedHours(carer(CARER), booking.getId(), candidate),
                    candidate.toString());
        }
        assertEquals(TimesheetStatus.NONE, booking.getTimesheetStatus());
    }

    @Test
    void nothingCanBeRecordedBeforeTheShiftStarts() {
        BookingService early = serviceAt(START.minusSeconds(1));
        TimesheetEntry yesterday = entry(START.minusSeconds(86_400), START.minusSeconds(57_600), 0);

        assertThrows(DomainConflictException.class,
                () -> early.submitWorkedHours(carer(CARER), booking.getId(), yesterday));
        assertThrows(DomainConflictException.class,
                () -> early.completeBooking(manager("fm", FACILITY), booking.getId(), yesterday, null));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void managerCannotReplaceACarersSubmissionWithoutGoingThroughCompletion() {
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));

        assertThrows(DomainConflictException.class, () -> service.submitWorkedHours(
                manager("fm", FACILITY), booking.getId(), entry(START, END, 90)));
        assertEquals(30, booking.getBreakMinutes());
    }

    @Test
    void completionWithoutChangesConfirmsTheSubmission() {
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));

        service.completeBooking(manager("fm", FACILITY), booking.getId(), TimesheetEntry.empty(), null);

        assertEquals(Booking.BookingStatus.COMPLETED, booking.getStatus());
        assertEquals(TimesheetStatus.CONFIRMED, booking.getTimesheetStatus());
        assertEquals("carer-sub", booking.getTimesheetSubmittedBy());
        assertEquals("fm", booking.getTimesheetConfirmedBy());
        assertEquals(NOW, booking.getTimesheetConfirmedAt());
        assertNull(booking.getTimesheetAdjustmentReason());
    }

    @Test
    void changingSubmittedValuesRequiresAReason() {
        service.submitWorkedHours(carer(CARER), booking.getId(),
                new TimesheetEntry(START, END, 30, "Stayed for handover"));
        SanitasPrincipal fm = manager("fm", FACILITY);

        assertThrows(DomainValidationException.class,
                () -> service.completeBooking(fm, booking.getId(), entry(null, null, 60), "  "));
        assertThrows(DomainValidationException.class, () -> service.completeBooking(
                fm, booking.getId(), new TimesheetEntry(null, null, null, "Rewritten"), null));
        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());

        service.completeBooking(fm, booking.getId(), entry(null, null, 60), "Break was one hour");

        assertEquals(new BigDecimal("7.00"), booking.getWorkedHours());
        assertEquals("Break was one hour", booking.getTimesheetAdjustmentReason());
        assertEquals("Stayed for handover", booking.getTimesheetNotes());
    }

    @Test
    void managerMustSupplyHoursWhenNoneWereSubmitted() {
        SanitasPrincipal fm = manager("fm", FACILITY);
        assertThrows(DomainValidationException.class,
                () -> service.completeBooking(fm, booking.getId(), TimesheetEntry.empty(), null));
        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());

        service.completeBooking(fm, booking.getId(), entry(START, END, 0), null);

        assertEquals("fm", booking.getTimesheetSubmittedBy());
        assertEquals("fm", booking.getTimesheetConfirmedBy());
        assertEquals(new BigDecimal("8.00"), booking.getWorkedHours());
    }

    @Test
    void recordedHoursBlockPulloutAndCancellation() {
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));
        SanitasPrincipal fm = manager("fm", FACILITY);

        DomainConflictException pullout = assertThrows(DomainConflictException.class,
                () -> service.pulloutCarer(carer(CARER), booking.getId(), CARER, "reason"));
        DomainConflictException cancel = assertThrows(DomainConflictException.class,
                () -> service.cancelBooking(fm, booking.getId(), "reason"));

        assertEquals(ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED, pullout.getReasonCode());
        assertEquals(ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED, cancel.getReasonCode());
        assertEquals(CARER, booking.getAssignedCarerId());
        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());
        verifyNoInteractions(kafka);
    }

    @Test
    void completedBookingRejectsCancelAndPulloutOnTerminalStatusRatherThanTimesheetLock() {
        SanitasPrincipal fm = manager("fm", FACILITY);
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));
        service.completeBooking(fm, booking.getId(), TimesheetEntry.empty(), null);

        DomainConflictException cancel = assertThrows(DomainConflictException.class,
                () -> service.cancelBooking(fm, booking.getId(), "Too late"));
        DomainConflictException pullout = assertThrows(DomainConflictException.class,
                () -> service.pulloutCarer(carer(CARER), booking.getId(), CARER, "Too late"));

        assertNull(cancel.getReasonCode());
        assertTrue(cancel.getMessage().contains("COMPLETED"));
        assertNull(pullout.getReasonCode());
        assertTrue(pullout.getMessage().contains("COMPLETED"));
    }

    @Test
    void carerSeesOwnTimesheetActorButNotTheManagers() {
        service.submitWorkedHours(carer(CARER), booking.getId(), entry(START, END, 30));
        service.completeBooking(manager("fm", FACILITY), booking.getId(), TimesheetEntry.empty(), null);

        BookingResponse forCarer = BookingResponse.from(booking, carer(CARER));
        assertEquals("carer-sub", forCarer.timesheetSubmittedBy());
        assertNull(forCarer.timesheetConfirmedBy());
        assertNull(forCarer.completedBy());
        assertNotNull(forCarer.timesheetConfirmedAt());
        assertEquals("fm", BookingResponse.from(booking, manager("fm", FACILITY)).timesheetConfirmedBy());
    }
}
