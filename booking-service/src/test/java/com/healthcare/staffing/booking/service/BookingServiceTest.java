package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.controller.BookingController;
import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID FAC_2 = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID CARER_1 = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final UUID CARER_2 = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private BookingIdempotencyRecordRepository idempotencyRecordRepository;

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingService = new BookingService(bookingRepository, idempotencyRecordRepository, kafkaTemplate);
    }

    private static SanitasPrincipal orgAdmin(String sub, UUID orgId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal facilityManager(String sub, UUID orgId, UUID... facilityIds) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS,
                        java.util.Arrays.stream(facilityIds).map(UUID::toString).toList())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal carerPrincipal(String sub, UUID orgId, UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(sub)
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static SanitasPrincipal reconciler(String clientId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject(clientId)
                .claim(SanitasJwtClaims.CLAIM_CLIENT_ID, clientId)
                .claim(SanitasJwtClaims.CLAIM_SCOPE, SanitasJwtClaims.SCOPE_INTERNAL_RECONCILE)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    private static Booking openBooking(UUID orgId, UUID facilityId) {
        return new Booking(
                orgId,
                facilityId,
                "DAY",
                Instant.parse("2027-05-01T08:00:00Z"),
                Instant.parse("2027-05-01T16:00:00Z"),
                "RN",
                new BigDecimal("35.00"),
                "London",
                null,
                List.of("BLS"),
                "admin-creator");
    }

    @Test
    void createBooking_ShouldCreateBookingWithTenancyAndActorAndEmitEvent() {
        SanitasPrincipal admin = orgAdmin("admin-sub-1", ORG_A);
        Instant startTime= Instant.now().plus(java.time.Duration.ofDays(1));
        Instant endTime= startTime.plus(java.time.Duration.ofHours(8));

        when(bookingRepository.saveAndFlush(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));

        Booking result = bookingService.createBooking(
                admin, null, FAC_1, "DAY", startTime, endTime,
                "RN", new BigDecimal("35.00"), "London", "ICU experience required", List.of("BLS", "ACLS"));

        assertNotNull(result);
        assertEquals(ORG_A, result.getOrganisationId());
        assertEquals(FAC_1, result.getFacilityId());
        assertEquals("admin-sub-1", result.getCreatedBy());
        assertEquals(Booking.BookingStatus.OPEN, result.getStatus());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(result.getId().toString()), eventCaptor.capture());
        BookingCreated createdEvent = assertInstanceOf(BookingCreated.class, eventCaptor.getValue());
        assertEquals(1, createdEvent.getSchemaVersion());
        assertNotNull(createdEvent.getOccurredAt());
        assertEquals(ORG_A, createdEvent.getOrganisationId());
        assertEquals("admin-sub-1", createdEvent.getActorId());
    }

    @Test
    void createBookingRejectsInvalidTimeRangeNonPositiveRateAndCrossTenantScope() {
        SanitasPrincipal admin = orgAdmin("admin-sub-1", ORG_A);
        SanitasPrincipal fm = facilityManager("fm-sub-1", ORG_A, FAC_1);
        Instant start= Instant.parse("2027-05-01T16:00:00Z");

        assertThrows(DomainValidationException.class, () -> bookingService.createBooking(
                admin, null, FAC_1, "DAY", start, start, "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));
        assertThrows(DomainValidationException.class, () -> bookingService.createBooking(
                admin, null, FAC_1, "DAY", start, start.minus(java.time.Duration.ofHours(1)), "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));
        assertThrows(InvalidHourlyRateException.class, () -> bookingService.createBooking(
                admin, null, FAC_1, "DAY", start, start.plus(java.time.Duration.ofHours(8)), "RN", BigDecimal.ZERO, "London", null, List.of("BLS")));
        // Cross-org spoof rejected
        assertThrows(DomainForbiddenException.class, () -> bookingService.createBooking(
                admin, ORG_B, FAC_1, "DAY", start, start.plus(java.time.Duration.ofHours(8)), "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));
        // Facility manager creating booking for unauthorized facility rejected
        assertThrows(DomainForbiddenException.class, () -> bookingService.createBooking(
                fm, ORG_A, FAC_2, "DAY", start, start.plus(java.time.Duration.ofHours(8)), "RN", new BigDecimal("35.00"), "London", null, List.of("BLS")));

        verifyNoInteractions(bookingRepository, kafkaTemplate);
    }

    @Test
    void cancelBooking_FromOpenAndBooked_CancelsRecordsActorAndReleasesAssignedCarer() {
        SanitasPrincipal admin = orgAdmin("admin-sub-cancel", ORG_A);
        SanitasPrincipal fm = facilityManager("fm-sub-cancel", ORG_A, FAC_1);

        Booking openBooking = openBooking(ORG_A, FAC_1);
        when(bookingRepository.findById(openBooking.getId())).thenReturn(Optional.of(openBooking));
        when(bookingRepository.saveAndFlush(openBooking)).thenReturn(openBooking);

        bookingService.cancelBooking(admin, openBooking.getId(), "No longer needed");

        assertEquals(Booking.BookingStatus.CANCELLED, openBooking.getStatus());
        assertNull(openBooking.getAssignedCarerId());
        assertEquals("admin-sub-cancel", openBooking.getCancelledBy());
        assertEquals("admin-sub-cancel", openBooking.getUpdatedBy());
        ArgumentCaptor<Object> openCancelCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(openBooking.getId().toString()), openCancelCaptor.capture());
        BookingCancelled openEvent = assertInstanceOf(BookingCancelled.class, openCancelCaptor.getValue());
        assertNull(openEvent.getPreviouslyAssignedCarerId());
        assertEquals("admin-sub-cancel", openEvent.getActorId());
        assertEquals(1, openEvent.getSchemaVersion());

        Booking bookedBooking = openBooking(ORG_A, FAC_1);
        bookedBooking.setStatus(Booking.BookingStatus.BOOKED);
        bookedBooking.setAssignedCarerId(CARER_1);
        bookedBooking.setAssignmentToken("tok-cancel-1");
        when(bookingRepository.findById(bookedBooking.getId())).thenReturn(Optional.of(bookedBooking));
        when(bookingRepository.saveAndFlush(bookedBooking)).thenReturn(bookedBooking);

        bookingService.cancelBooking(fm, bookedBooking.getId(), "Ward closed");

        assertEquals(Booking.BookingStatus.CANCELLED, bookedBooking.getStatus());
        assertNull(bookedBooking.getAssignedCarerId());
        assertNull(bookedBooking.getAssignmentToken());
        assertNull(bookedBooking.getBookedBy());
        assertEquals("fm-sub-cancel", bookedBooking.getCancelledBy());
        ArgumentCaptor<Object> bookedCancelCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(bookedBooking.getId().toString()), bookedCancelCaptor.capture());
        BookingCancelled bookedEvent = assertInstanceOf(BookingCancelled.class, bookedCancelCaptor.getValue());
        assertEquals(CARER_1, bookedEvent.getPreviouslyAssignedCarerId());
        assertEquals("fm-sub-cancel", bookedEvent.getActorId());
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"CANCELLED", "COMPLETED"})
    void cancelBookingRejectsTerminalStatuses(Booking.BookingStatus status) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.cancelBooking(orgAdmin("admin", ORG_A), booking.getId(), "Duplicate cancel"));
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"BOOKED", "CANCELLED", "COMPLETED"})
    void bookCarerRejectsNonOpenStatuses(Booking.BookingStatus status) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        DomainConflictException ex = assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(orgAdmin("admin", ORG_A), booking.getId(), CARER_1));
        assertEquals(ConflictReasonCodes.SHIFT_NOT_OPEN, ex.getReasonCode());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void bookCarerDoesNotEmitKafkaEventWhenOptimisticLockFailsOnFlush() {
        Booking booking = openBooking(ORG_A, FAC_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking))
                .thenThrow(new ObjectOptimisticLockingFailureException(Booking.class, booking.getId()));

        assertThrows(ObjectOptimisticLockingFailureException.class,
                () -> bookingService.bookCarer(orgAdmin("admin", ORG_A), booking.getId(), CARER_1));
        verify(bookingRepository).saveAndFlush(booking);
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void pulloutCarerFromBookedReopensBookingRecordsActorAndEmitsEvent() {
        SanitasPrincipal carer = carerPrincipal("carer-sub-1", ORG_A, CARER_1);
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        bookingService.pulloutCarer(carer, booking.getId(), CARER_1, "Sickness");

        assertEquals(Booking.BookingStatus.OPEN, booking.getStatus());
        assertNull(booking.getAssignedCarerId());
        assertNull(booking.getBookedBy());
        assertEquals("carer-sub-1", booking.getUpdatedBy());
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingPullout event = assertInstanceOf(BookingPullout.class, eventCaptor.getValue());
        assertEquals("carer-sub-1", event.getActorId());
        assertEquals(1, event.getSchemaVersion());
    }

    @Test
    void systemReconcilerRecordsSystemActorPrefixOnCompensationPullout() {
        SanitasPrincipal sysReconciler = reconciler("booking-orchestration-reconciler");
        Booking booking = openBooking(ORG_B, FAC_2);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        booking.setAssignmentToken("saga-1:book");
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        bookingService.pulloutCarer(sysReconciler, booking.getId(), CARER_1, "System rollback",
                "saga-1:rollback-pullout", "saga-1:book");

        assertEquals("SYSTEM:booking-orchestration-reconciler", booking.getUpdatedBy());
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingPullout event = assertInstanceOf(BookingPullout.class, eventCaptor.getValue());
        assertEquals("SYSTEM:booking-orchestration-reconciler", event.getActorId());
    }

    @Test
    void enforcesCrossOrgCrossFacilityAndCarerSelfOwnershipAcrossOperations() {
        Booking orgBFac2Booking = openBooking(ORG_B, FAC_2);
        Booking orgAFac2Booking = openBooking(ORG_A, FAC_2);
        Booking orgAFac1BookedToCarer2 = openBooking(ORG_A, FAC_1);
        orgAFac1BookedToCarer2.setStatus(Booking.BookingStatus.BOOKED);
        orgAFac1BookedToCarer2.setAssignedCarerId(CARER_2);

        when(bookingRepository.findById(orgBFac2Booking.getId())).thenReturn(Optional.of(orgBFac2Booking));
        when(bookingRepository.findById(orgAFac2Booking.getId())).thenReturn(Optional.of(orgAFac2Booking));
        when(bookingRepository.findById(orgAFac1BookedToCarer2.getId())).thenReturn(Optional.of(orgAFac1BookedToCarer2));

        SanitasPrincipal adminOrgA = orgAdmin("admin-a", ORG_A);
        SanitasPrincipal fmFac1 = facilityManager("fm-1", ORG_A, FAC_1);
        SanitasPrincipal carer1 = carerPrincipal("carer-1", ORG_A, CARER_1);

        // Cross-org blocked for ORG_ADMIN
        assertThrows(DomainForbiddenException.class, () -> bookingService.getBooking(adminOrgA, orgBFac2Booking.getId()));
        assertThrows(DomainForbiddenException.class, () -> bookingService.cancelBooking(adminOrgA, orgBFac2Booking.getId(), "x"));
        assertThrows(DomainForbiddenException.class, () -> bookingService.bookCarer(adminOrgA, orgBFac2Booking.getId(), CARER_1));

        // Cross-facility blocked for FACILITY_MANAGER
        assertThrows(DomainForbiddenException.class, () -> bookingService.getBooking(fmFac1, orgAFac2Booking.getId()));
        assertThrows(DomainForbiddenException.class, () -> bookingService.completeBooking(fmFac1, orgAFac2Booking.getId()));
        assertThrows(DomainForbiddenException.class, () -> bookingService.bookCarer(fmFac1, orgAFac2Booking.getId(), CARER_1));

        // CARER cannot book/pullout for another carerId (fails before DB lookup)
        assertThrows(DomainForbiddenException.class, () -> bookingService.bookCarer(carer1, orgAFac2Booking.getId(), CARER_2));
        assertThrows(DomainForbiddenException.class, () -> bookingService.pulloutCarer(carer1, orgAFac2Booking.getId(), CARER_2, "x"));

        // CARER cannot view another carer's BOOKED shift or cross-org shift
        assertThrows(DomainForbiddenException.class, () -> bookingService.getBooking(carer1, orgAFac1BookedToCarer2.getId()));
        assertThrows(DomainForbiddenException.class, () -> bookingService.getBooking(carer1, orgBFac2Booking.getId()));

        // CARER CAN view an OPEN shift in their own org
        assertSame(orgAFac2Booking, bookingService.getBooking(carer1, orgAFac2Booking.getId()));

        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void getBookingsQueriesStrictlyWithinCallerTenancyScope() {
        Booking b = openBooking(ORG_A, FAC_1);
        when(bookingRepository.findByOrganisationId(eq(ORG_A), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(b)));
        when(bookingRepository.findByOrganisationIdAndFacilityIdIn(eq(ORG_A), eq(Set.of(FAC_1)), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(b)));
        when(bookingRepository.findVisibleForCarer(eq(ORG_A), eq(Booking.BookingStatus.OPEN), eq(CARER_1), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(b)));

        PageResponse<BookingResponse> adminPage = bookingService.getBookings(orgAdmin("a", ORG_A), 0, 10);
        PageResponse<BookingResponse> fmPage = bookingService.getBookings(facilityManager("f", ORG_A, FAC_1), 0, 10);
        PageResponse<BookingResponse> carerPage = bookingService.getBookings(carerPrincipal("c", ORG_A, CARER_1), 0, 10);

        assertEquals(1, adminPage.content().size());
        assertEquals(1, fmPage.content().size());
        assertEquals(1, carerPage.content().size());
        verify(bookingRepository, never()).findAll(any(Pageable.class));
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"OPEN", "CANCELLED", "COMPLETED"})
    void pulloutCarerRejectsNonBookedStatuses(Booking.BookingStatus status) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(status);
        booking.setAssignedCarerId(status == Booking.BookingStatus.COMPLETED ? CARER_1 : null);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.pulloutCarer(orgAdmin("admin", ORG_A), booking.getId(), CARER_1, "reason"));
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void pulloutCarerThrowsDomainConflictExceptionWhenCarerNotAssigned() {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.pulloutCarer(orgAdmin("admin", ORG_A), booking.getId(), CARER_2, "reason"));
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    @Test
    void completeBookingFromBookedMarksCompletedPreservesAssignedCarerAndEmitsEventWithActor() {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        Booking completed = bookingService.completeBooking(facilityManager("fm-completer", ORG_A, FAC_1), booking.getId());

        assertEquals(Booking.BookingStatus.COMPLETED, completed.getStatus());
        assertEquals(CARER_1, completed.getAssignedCarerId());
        assertEquals("fm-completer", completed.getCompletedBy());
        assertEquals("fm-completer", completed.getUpdatedBy());
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingCompleted completedEvent = assertInstanceOf(BookingCompleted.class, eventCaptor.getValue());
        assertEquals(booking.getId(), completedEvent.getBookingId());
        assertEquals(CARER_1, completedEvent.getAssignedCarerId());
        assertEquals("fm-completer", completedEvent.getActorId());
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"OPEN", "CANCELLED", "COMPLETED"})
    void completeBookingRejectsNonBookedStatuses(Booking.BookingStatus status) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class,
                () -> bookingService.completeBooking(orgAdmin("admin", ORG_A), booking.getId()));
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    @Test
    void completeBookingThrowsNotFoundWhenMissing() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> bookingService.completeBooking(orgAdmin("admin", ORG_A), missingId));
    }

    @ParameterizedTest
    @EnumSource(value = Booking.BookingStatus.class, names = {"BOOKED", "CANCELLED", "COMPLETED"})
    void updateBookingRejectsNonOpenStatuses(Booking.BookingStatus status) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(status);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        BookingUpdates updates = new BookingUpdates();
        updates.setSpecialRequirements("Updated notes");

        assertThrows(DomainConflictException.class,
                () -> bookingService.updateBooking(orgAdmin("admin", ORG_A), booking.getId(), updates, "edit"));
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void updateBookingSupportsStartAndEndTimeUpdatesOnOpenBookingsAndRecordsActor() {
        Instant initialStart= Instant.parse("2027-05-01T08:00:00Z");
        Instant initialEnd= Instant.parse("2027-05-01T16:00:00Z");
        Booking booking = openBooking(ORG_A, FAC_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);
        SanitasPrincipal admin = orgAdmin("admin-editor", ORG_A);

        BookingUpdates invalidStart = new BookingUpdates();
        invalidStart.setStartTime(initialEnd);
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(admin, booking.getId(), invalidStart, "bad time"));

        BookingUpdates invalidEnd = new BookingUpdates();
        invalidEnd.setEndTime(initialStart.minus(java.time.Duration.ofHours(1)));
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(admin, booking.getId(), invalidEnd, "bad time"));

        Instant newStart= Instant.parse("2027-05-01T09:00:00Z");
        Instant newEnd= Instant.parse("2027-05-01T17:00:00Z");
        BookingUpdates validUpdate = new BookingUpdates();
        validUpdate.setStartTime(newStart);
        validUpdate.setEndTime(newEnd);

        Booking updated = bookingService.updateBooking(admin, booking.getId(), validUpdate, "Shift time shifted");
        assertEquals(newStart, updated.getStartTime());
        assertEquals(newEnd, updated.getEndTime());
        assertEquals("admin-editor", updated.getUpdatedBy());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), eventCaptor.capture());
        BookingModified modified = assertInstanceOf(BookingModified.class, eventCaptor.getValue());
        assertEquals("admin-editor", modified.getActorId());
        assertEquals(newStart, modified.getChanges().getStartTime());
        assertEquals(newEnd, modified.getChanges().getEndTime());
    }

    static Stream<Arguments> numericRates() {
        return Stream.of(
                Arguments.of(new BigDecimal("27"), new BigDecimal("27.00")),
                Arguments.of(new BigDecimal("27.5"), new BigDecimal("27.50")),
                Arguments.of(new BigDecimal("27.50"), new BigDecimal("27.50"))
        );
    }

    @ParameterizedTest
    @MethodSource("numericRates")
    void updateBookingAcceptsTypedDecimalRates(BigDecimal input, BigDecimal expected) {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        BookingUpdates updates = new BookingUpdates();
        updates.setHourlyRate(input);
        bookingService.updateBooking(orgAdmin("admin", ORG_A), booking.getId(), updates, "test");

        assertEquals(expected, booking.getHourlyRate());
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), event.capture());
        BookingModified modified = assertInstanceOf(BookingModified.class, event.getValue());
        assertEquals(expected, modified.getChanges().getHourlyRate());
    }

    @Test
    void updateRequestPreservesDecimalPrecisionAndRejectsQuotedStringOrUnknownField() {
        JsonMapper mapper = JsonMapper.builder().build();
        var request = mapper.readValue(
                "{\"updates\":{\"hourlyRate\":27.1234567890123456789}}",
                BookingController.UpdateBookingRequest.class);
        assertEquals(new BigDecimal("27.1234567890123456789"), request.getUpdates().getHourlyRate());

        DatabindException stringRateEx = assertThrows(DatabindException.class, () -> mapper.readValue(
                "{\"updates\":{\"hourlyRate\":\"27.50\"}}",
                BookingController.UpdateBookingRequest.class));
        assertInstanceOf(DomainValidationException.class, stringRateEx.getCause());

        DatabindException unknownFieldEx = assertThrows(DatabindException.class, () -> mapper.readValue(
                "{\"updates\":{\"unexpectedField\":\"bad\"}}",
                BookingController.UpdateBookingRequest.class));
        assertInstanceOf(DomainValidationException.class, unknownFieldEx.getCause());
    }

    @Test
    void updateBookingRejectsRateThatDatabaseWouldRoundOrIsNonPositive() {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setHourlyRate(new BigDecimal("25"));
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        BookingUpdates threeDecimals = new BookingUpdates();
        threeDecimals.setHourlyRate(new BigDecimal("27.501"));
        assertThrows(InvalidHourlyRateException.class,
                () -> bookingService.updateBooking(orgAdmin("admin", ORG_A), booking.getId(), threeDecimals, "test"));

        BookingUpdates nonPositive = new BookingUpdates();
        nonPositive.setHourlyRate(new BigDecimal("-5.00"));
        assertThrows(InvalidHourlyRateException.class,
                () -> bookingService.updateBooking(orgAdmin("admin", ORG_A), booking.getId(), nonPositive, "test"));

        assertEquals(new BigDecimal("25"), booking.getHourlyRate());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void getBookingThrowsResourceNotFoundExceptionWhenMissing() {
        UUID missingId = UUID.randomUUID();
        when(bookingRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> bookingService.getBooking(orgAdmin("admin", ORG_A), missingId));
    }

    @Test
    void updateBookingRejectsNullUpdates() {
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(orgAdmin("admin", ORG_A), UUID.randomUUID(), null, "test"));
    }

    @Test
    void bookCarerWithIdempotencyKeyStoresTokenAndReplaysWithoutDuplicateEvent() {
        SanitasPrincipal admin = orgAdmin("admin-idem", ORG_A);
        Booking booking = openBooking(ORG_A, FAC_1);
        String key = "orch-1:book";
        String fingerprint = "BOOK:" + booking.getId() + ":" + CARER_1;

        when(idempotencyRecordRepository.findById(key)).thenReturn(Optional.empty());
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        bookingService.bookCarer(admin, booking.getId(), CARER_1, key);

        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());
        assertEquals(CARER_1, booking.getAssignedCarerId());
        assertEquals(key, booking.getAssignmentToken());
        assertEquals("admin-idem", booking.getBookedBy());
        ArgumentCaptor<BookingIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(BookingIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        assertEquals(fingerprint, recordCaptor.getValue().getRequestFingerprint());
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(booking.getId().toString()), any(BookingBooked.class));

        // Replay returns cleanly with no DB write or duplicate event
        when(idempotencyRecordRepository.findById(key)).thenReturn(Optional.of(recordCaptor.getValue()));
        bookingService.bookCarer(admin, booking.getId(), CARER_1, key);
        verify(bookingRepository, times(1)).saveAndFlush(booking);
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(booking.getId().toString()), any(BookingBooked.class));

        // Cross-org caller attempting to replay the same key is rejected BEFORE idempotency hit
        assertThrows(DomainForbiddenException.class,
                () -> bookingService.bookCarer(orgAdmin("other-org", ORG_B), booking.getId(), CARER_1, key));
    }

    @Test
    void bookCarerRejectsIdempotencyKeyReuseWithDifferentParameters() {
        Booking booking = openBooking(ORG_A, FAC_1);
        Booking otherBooking = openBooking(ORG_A, FAC_1);
        String key = "orch-2:book";
        BookingIdempotencyRecord existing = new BookingIdempotencyRecord(
                key, "BOOK", booking.getId(), CARER_1, "BOOK:" + booking.getId() + ":" + CARER_1);
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.findById(otherBooking.getId())).thenReturn(Optional.of(otherBooking));
        when(idempotencyRecordRepository.findById(key)).thenReturn(Optional.of(existing));

        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(orgAdmin("admin", ORG_A), booking.getId(), CARER_2, key));
        assertThrows(DomainConflictException.class,
                () -> bookingService.bookCarer(orgAdmin("admin", ORG_A), otherBooking.getId(), CARER_1, key));
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void pulloutCarerWithIdempotencyKeyReplaysWithoutDuplicateEventAndRejectsParameterMismatch() {
        SanitasPrincipal admin = orgAdmin("admin-pullout", ORG_A);
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        booking.setAssignmentToken("orch-3:book");
        String pulloutKey = "orch-3:pullout";

        when(idempotencyRecordRepository.findById(pulloutKey)).thenReturn(Optional.empty());
        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        bookingService.pulloutCarer(admin, booking.getId(), CARER_1, "Compensation", pulloutKey, "orch-3:book");

        assertEquals(Booking.BookingStatus.OPEN, booking.getStatus());
        assertNull(booking.getAssignedCarerId());
        assertNull(booking.getAssignmentToken());
        ArgumentCaptor<BookingIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(BookingIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(booking.getId().toString()), any(BookingPullout.class));

        when(idempotencyRecordRepository.findById(pulloutKey)).thenReturn(Optional.of(recordCaptor.getValue()));
        bookingService.pulloutCarer(admin, booking.getId(), CARER_1, "Compensation", pulloutKey, "orch-3:book");
        verify(bookingRepository, times(1)).saveAndFlush(booking);
        verify(kafkaTemplate, times(1)).send(eq("booking-events"), eq(booking.getId().toString()), any(BookingPullout.class));

        assertThrows(DomainConflictException.class, () -> bookingService.pulloutCarer(
                admin, booking.getId(), CARER_1, "Compensation", pulloutKey, "other-token"));
    }

    @Test
    void pulloutCarerRejectsStaleAssignmentTokenEvenWhenSameCarerIsReassigned() {
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignedCarerId(CARER_1);
        booking.setAssignmentToken("new-saga:book");

        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(DomainConflictException.class, () -> bookingService.pulloutCarer(
                orgAdmin("admin", ORG_A), booking.getId(), CARER_1, "Stale compensation", null, "old-saga:book"));

        assertEquals(Booking.BookingStatus.BOOKED, booking.getStatus());
        assertEquals(CARER_1, booking.getAssignedCarerId());
        assertEquals("new-saga:book", booking.getAssignmentToken());
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void bookAndPulloutRejectMalformedIdempotencyKeyOrAssignmentToken() {
        SanitasPrincipal admin = orgAdmin("admin", ORG_A);
        UUID bookingId = UUID.randomUUID();

        assertThrows(DomainValidationException.class,
                () -> bookingService.bookCarer(admin, bookingId, CARER_1, "bad key with spaces"));
        assertThrows(DomainValidationException.class,
                () -> bookingService.pulloutCarer(admin, bookingId, CARER_1, "reason", "bad key", null));
        assertThrows(DomainValidationException.class,
                () -> bookingService.pulloutCarer(admin, bookingId, CARER_1, "reason", null, "bad token!"));
        verifyNoInteractions(bookingRepository, idempotencyRecordRepository, kafkaTemplate);
    }

    @Test
    void updateBookingRejectsHalfCoordinatePairOrLocationChangeWithoutNewCoordinates() {
        SanitasPrincipal admin = orgAdmin("admin-geo", ORG_A);
        Booking booking = openBooking(ORG_A, FAC_1);
        booking.setLatitude(51.5074);
        booking.setLongitude(-0.1278);

        when(bookingRepository.findById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepository.saveAndFlush(booking)).thenReturn(booking);

        // Sending only latitude is rejected (never mixed with stale longitude; F2)
        BookingUpdates halfPair = new BookingUpdates();
        halfPair.setLatitude(53.4808);
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(admin, booking.getId(), halfPair, "partial"));

        // Changing location on a booking with existing coordinates without new pair is rejected (F2)
        BookingUpdates staleCoords = new BookingUpdates();
        staleCoords.setLocation("Manchester");
        assertThrows(DomainValidationException.class,
                () -> bookingService.updateBooking(admin, booking.getId(), staleCoords, "stale"));
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(kafkaTemplate);

        // Changing location WITH a new coordinate pair succeeds and emits all three fields
        BookingUpdates validMove = new BookingUpdates();
        validMove.setLocation("Manchester");
        validMove.setLatitude(53.4808);
        validMove.setLongitude(-2.2426);
        Booking updated = bookingService.updateBooking(admin, booking.getId(), validMove, "Relocated");

        assertEquals("Manchester", updated.getLocation());
        assertEquals(53.4808, updated.getLatitude());
        assertEquals(-2.2426, updated.getLongitude());
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("booking-events"), eq(booking.getId().toString()), captor.capture());
        BookingModified event = assertInstanceOf(BookingModified.class, captor.getValue());
        assertEquals("Manchester", event.getChanges().getLocation());
        assertEquals(53.4808, event.getChanges().getLatitude());
        assertEquals(-2.2426, event.getChanges().getLongitude());
    }
}
