package com.healthcare.staffing.invitation.service;

import com.healthcare.staffing.invitation.client.BookingLockClient;
import com.healthcare.staffing.invitation.client.BookingLookupClient;
import com.healthcare.staffing.invitation.client.CarerLookupClient;
import com.healthcare.staffing.invitation.client.OrchestrationClient;
import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import com.healthcare.staffing.invitation.dto.AvailabilityBlockSummary;
import com.healthcare.staffing.invitation.dto.BookingSummary;
import com.healthcare.staffing.invitation.dto.CarerSummary;
import com.healthcare.staffing.invitation.dto.InvitationDecision;
import com.healthcare.staffing.invitation.dto.InvitationResponse;
import com.healthcare.staffing.invitation.repository.InvitationIdempotencyRecordRepository;
import com.healthcare.staffing.invitation.repository.InvitationRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.DownstreamServiceException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.invitation.InvitationAccepted;
import com.healthcare.staffing.shared.events.invitation.InvitationCreated;
import com.healthcare.staffing.shared.events.invitation.InvitationDeclined;
import com.healthcare.staffing.shared.events.invitation.InvitationExpired;
import com.healthcare.staffing.shared.events.invitation.InvitationSupersedeReason;
import com.healthcare.staffing.shared.events.invitation.InvitationSuperseded;
import com.healthcare.staffing.shared.events.invitation.InvitationWithdrawalReason;
import com.healthcare.staffing.shared.events.invitation.InvitationWithdrawn;
import com.healthcare.staffing.shared.security.SanitasJwtClaims;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InvitationServiceTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID FAC_1 = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID FAC_2 = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final Instant NOW = Instant.parse("2027-05-01T08:00:00Z");
    private static final Instant SHIFT_START = NOW.plus(Duration.ofHours(48));
    private static final Instant SHIFT_END = SHIFT_START.plus(Duration.ofHours(8));

    @Mock
    private InvitationRepository invitationRepository;

    @Mock
    private InvitationIdempotencyRecordRepository idempotencyRecordRepository;

    @Mock
    private BookingLookupClient bookingLookupClient;

    @Mock
    private BookingLockClient bookingLockClient;

    @Mock
    private CarerLookupClient carerLookupClient;

    @Mock
    private OrchestrationClient orchestrationClient;

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private InvitationService invitationService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        invitationService = new InvitationService(
                invitationRepository,
                idempotencyRecordRepository,
                bookingLookupClient,
                bookingLockClient,
                carerLookupClient,
                orchestrationClient,
                kafkaTemplate,
                fixedClock,
                50,
                20,
                24);
    }

    private void stubSaveAndFindById() {
        Map<UUID, Invitation> store = new ConcurrentHashMap<>();
        when(invitationRepository.saveAndFlush(any(Invitation.class))).thenAnswer(inv -> {
            Invitation saved = inv.getArgument(0);
            store.put(saved.getId(), saved);
            return saved;
        });
        when(invitationRepository.findById(any(UUID.class))).thenAnswer(inv ->
                Optional.ofNullable(store.get(inv.getArgument(0))));
    }

    private static SanitasPrincipal facilityManager(UUID orgId, UUID... facilities) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("fm-sub-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_FACILITY_MANAGER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_FACILITY_IDS, List.of(facilities).stream().map(UUID::toString).toList())
                .build());
    }

    private static SanitasPrincipal orgAdmin(UUID orgId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("admin-sub-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_ORG_ADMIN))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .build());
    }

    private static SanitasPrincipal carerPrincipal(UUID orgId, UUID carerId) {
        return SanitasPrincipal.fromJwt(Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .subject("carer-sub-1")
                .claim(SanitasJwtClaims.CLAIM_ROLES, List.of(SanitasJwtClaims.ROLE_CARER))
                .claim(SanitasJwtClaims.CLAIM_ORG_ID, orgId.toString())
                .claim(SanitasJwtClaims.CLAIM_CARER_ID, carerId.toString())
                .build());
    }

    private static BookingSummary openBooking(UUID bookingId, Instant start, Instant end) {
        return new BookingSummary(
                bookingId, ORG_A, FAC_1, start, end, "RN", new BigDecimal("38.50"),
                "London", 51.5074, -0.1278, List.of("BLS"), "OPEN", null);
    }

    private static CarerSummary eligibleCarer(UUID carerId) {
        return new CarerSummary(
                carerId, ORG_A, "RN", List.of("BLS", "ACLS"),
                "London", 51.5150, -0.1410, "CITIZEN", 25, "ACTIVE");
    }

    @Test
    void createInvitationSucceedsWithDefaultExpiryCappedAtShiftStartAndEmitsV1Event() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        // Shift starts in 6 hours (< 24h default expiry) -> expiry must be capped at shift startTime
        Instant soonStart = NOW.plus(Duration.ofHours(6));
        Instant soonEnd = soonStart.plus(Duration.ofHours(8));

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, soonStart, soonEnd));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        stubSaveAndFindById();

        Invitation created = invitationService.createInvitation(
                facilityManager(ORG_A, FAC_1), bookingId, carerId, "  Preferred ward nurse  ", null, null);

        assertEquals(InvitationStatus.PENDING, created.getStatus());
        assertTrue(created.isLockSynced());
        assertEquals(soonStart, created.getExpiresAt());
        assertEquals(new BigDecimal("38.50"), created.getOfferedHourlyRate());
        assertEquals("Preferred ward nurse", created.getMessage());
        assertEquals("fm-sub-1", created.getInvitedBy());
        assertTrue(created.getSoftExclusionReasons().isEmpty());

        verify(bookingLockClient).acquireLock(created.getId(), bookingId, carerId, soonStart, 0L, false);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(created.getId().toString()), eventCaptor.capture());
        InvitationCreated event = assertInstanceOf(InvitationCreated.class, eventCaptor.getValue());
        assertEquals(1, event.getSchemaVersion());
        assertEquals(soonStart, event.getExpiresAt());
        assertEquals("fm-sub-1", event.getActorId());
    }

    @Test
    void createInvitationAllowsTargetedInviteWithSoftTravelExclusion() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        // Reading to London (~36 miles): inside 50-mile hard catchment, exceeds 15-mile carer preference
        CarerSummary preferredCarer = new CarerSummary(
                carerId, ORG_A, "RN", List.of("BLS"),
                "Reading", 51.4543, -0.9781, "CITIZEN", 15, "ACTIVE");

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(carerLookupClient.getCarer(carerId)).thenReturn(preferredCarer);
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        stubSaveAndFindById();

        Invitation created = invitationService.createInvitation(
                facilityManager(ORG_A, FAC_1), bookingId, carerId, "Would love you on this shift", null, null);

        assertEquals(List.of("EXCEEDS_CARER_TRAVEL_RADIUS"), created.getSoftExclusionReasons());
        assertEquals(NOW.plus(Duration.ofHours(24)), created.getExpiresAt());
    }

    @Test
    void createInvitationRejectsAllHardConflictConditionsWithAgreedReasonCodes() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);

        // 1. SHIFT_NOT_OPEN
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END, "RN", new BigDecimal("35.00"),
                "London", 51.5074, -0.1278, List.of("BLS"), "BOOKED", UUID.randomUUID()));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        assertEquals(ConflictReasonCodes.SHIFT_NOT_OPEN,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        // 2. SHIFT_ALREADY_STARTED (within 15m of start)
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(
                openBooking(bookingId, NOW.plus(Duration.ofMinutes(15)), NOW.plus(Duration.ofHours(8))));
        assertEquals(ConflictReasonCodes.SHIFT_ALREADY_STARTED,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        // 3. CARER_NOT_ELIGIBLE (missing required qualification)
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(carerLookupClient.getCarer(carerId)).thenReturn(new CarerSummary(
                carerId, ORG_A, "RN", List.of(), "London", 51.5150, -0.1410, "CITIZEN", 25, "ACTIVE"));
        assertEquals(ConflictReasonCodes.CARER_NOT_ELIGIBLE,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        // 4. CARER_UNAVAILABLE_OVERLAP
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of(
                new AvailabilityBlockSummary(UUID.randomUUID(), carerId, UUID.randomUUID(),
                        SHIFT_START.plus(Duration.ofHours(2)), SHIFT_END.plus(Duration.ofHours(2)))));
        assertEquals(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        // 5. DUPLICATE_PENDING_INVITATION (counts both PREPARING and PENDING)
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(true);
        assertEquals(ConflictReasonCodes.DUPLICATE_PENDING_INVITATION,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        // 6. SHIFT_INVITATION_LIMIT_REACHED (counts both PREPARING and PENDING)
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(20L);
        assertEquals(ConflictReasonCodes.SHIFT_INVITATION_LIMIT_REACHED,
                assertThrows(DomainConflictException.class,
                        () -> invitationService.createInvitation(fm, bookingId, carerId, null, null, null))
                        .getReasonCode());

        verify(invitationRepository, never()).saveAndFlush(any());
        verifyNoInteractions(bookingLockClient);
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void createInvitationEnforcesCustomExpiryBounds() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);
        Instant farStart = NOW.plus(Duration.ofDays(10));
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, farStart, farStart.plus(Duration.ofHours(8))));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());

        // Too soon (< now + 15m) -> 400
        assertThrows(DomainValidationException.class, () -> invitationService.createInvitation(
                fm, bookingId, carerId, null, NOW.plus(Duration.ofMinutes(14)), null));

        // Too far (> now + 7d) -> 400
        assertThrows(DomainValidationException.class, () -> invitationService.createInvitation(
                fm, bookingId, carerId, null, NOW.plus(Duration.ofDays(8)), null));

        // After booking.startTime -> 400
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        assertThrows(DomainValidationException.class, () -> invitationService.createInvitation(
                fm, bookingId, carerId, null, SHIFT_START.plus(Duration.ofMinutes(1)), null));
    }

    @Test
    void createInvitationReplaysIdempotentlyAndRejectsMismatchedKeyReuse() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        stubSaveAndFindById();

        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        when(idempotencyRecordRepository.findById("inv-key-1")).thenReturn(Optional.empty());

        Invitation first = invitationService.createInvitation(fm, bookingId, carerId, "Hello", null, "inv-key-1");
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        InvitationIdempotencyRecord storedRecord = recordCaptor.getValue();

        // Exact replay returns stored invitation without calling booking/carer services, lock client, or Kafka again
        when(idempotencyRecordRepository.findById("inv-key-1")).thenReturn(Optional.of(storedRecord));

        Invitation replayed = invitationService.createInvitation(fm, bookingId, carerId, "Hello", null, "inv-key-1");
        assertEquals(first.getId(), replayed.getId());
        verify(invitationRepository, times(2)).saveAndFlush(any()); // Tx 1 PREPARING + Tx 2 PENDING
        verify(bookingLockClient, times(1)).acquireLock(any(), any(), any(), any(), anyLong(), anyBoolean());
        verify(kafkaTemplate, times(1)).send(any(), any(), any());

        // Different payload with same key -> 409 Conflict
        assertThrows(DomainConflictException.class, () -> invitationService.createInvitation(
                fm, bookingId, carerId, "Different message", null, "inv-key-1"));
    }

    @Test
    void readEndpointsEnforceTenancyFacilityScopingAndHideInvitedByFromCarers() {
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Invitation inv = new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), "Msg", List.of(), NOW.plus(Duration.ofHours(12)), "fm-sub-1", NOW);

        when(invitationRepository.findById(inv.getId())).thenReturn(Optional.of(inv));

        // Foreign org admin -> 403
        assertThrows(DomainForbiddenException.class, () -> invitationService.getInvitation(orgAdmin(ORG_B), inv.getId()));
        // Wrong facility manager -> 403
        assertThrows(DomainForbiddenException.class, () -> invitationService.getInvitation(facilityManager(ORG_A, FAC_2), inv.getId()));
        // Another carer -> 403
        assertThrows(DomainForbiddenException.class, () -> invitationService.getInvitation(carerPrincipal(ORG_A, otherCarerId), inv.getId()));
        // Invited carer succeeds and response hides invitedBy
        Invitation fetched = invitationService.getInvitation(carerPrincipal(ORG_A, carerId), inv.getId());
        assertNull(InvitationResponse.from(fetched, carerPrincipal(ORG_A, carerId)).invitedBy());
        assertEquals("fm-sub-1", InvitationResponse.from(fetched, facilityManager(ORG_A, FAC_1)).invitedBy());

        // Carer cannot list another carer's inbox
        assertThrows(DomainForbiddenException.class, () -> invitationService.listCarerInvitations(
                carerPrincipal(ORG_A, otherCarerId), carerId, null, 0, 20));

        // Carer listing own inbox returns paginated response with invitedBy omitted
        when(invitationRepository.findByCarerIdAndOrganisationIdAndStatus(
                eq(carerId), eq(ORG_A), eq(InvitationStatus.PENDING), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(inv)));
        PageResponse<InvitationResponse> page = invitationService.listCarerInvitations(
                carerPrincipal(ORG_A, carerId), carerId, InvitationStatus.PENDING, 0, 20);
        assertEquals(1, page.totalElements());
        assertNull(page.content().getFirst().invitedBy());

        // Facility manager listing shift invitations for unauthorised facility -> 403
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        assertThrows(DomainForbiddenException.class, () -> invitationService.listShiftInvitations(
                facilityManager(ORG_A, FAC_2), bookingId, null, 0, 20));
    }

    private Invitation pendingExpiringAt(UUID bookingId, UUID carerId, Instant expiresAt) {
        return new Invitation(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), "Msg", List.of(), expiresAt, "fm-sub-1", NOW.minus(Duration.ofDays(1)));
    }

    @Test
    void createExpiresOverdueInvitationsFirstAndKeepsTheShiftDetailsAsOffered() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation overdue = pendingExpiringAt(bookingId, carerId, NOW);
        Invitation live = pendingExpiringAt(bookingId, UUID.randomUUID(), NOW.plusSeconds(60));

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.findByBookingIdAndStatus(bookingId, InvitationStatus.PENDING))
                .thenReturn(List.of(overdue, live));
        when(invitationRepository.saveAllAndFlush(List.of(overdue))).thenReturn(List.of(overdue));
        stubSaveAndFindById();

        Invitation created = invitationService.createInvitation(
                facilityManager(ORG_A, FAC_1), bookingId, carerId, null, null, null);

        assertEquals(InvitationStatus.EXPIRED, overdue.getStatus());
        assertEquals(InvitationStatus.PENDING, live.getStatus());
        verify(bookingLockClient).releaseLock(overdue.getId(), bookingId, carerId);
        assertEquals(SHIFT_START, created.getShiftStartTime());
        assertEquals(SHIFT_END, created.getShiftEndTime());
        assertEquals("London", created.getShiftLocation());
        InvitationResponse response = InvitationResponse.from(created, carerPrincipal(ORG_A, carerId));
        assertEquals(new BigDecimal("38.50"), response.offeredHourlyRate());
        assertEquals("London", response.shiftLocation());

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(2)).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), any(), events.capture());
        InvitationExpired expired = assertInstanceOf(InvitationExpired.class, events.getAllValues().getFirst());
        assertEquals(overdue.getId(), expired.getInvitationId());
        assertInstanceOf(InvitationCreated.class, events.getAllValues().getLast());
    }

    @Test
    void rejectedCreateDoesNotPublishAnExpiryThatWillBeRolledBack() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation overdue = pendingExpiringAt(bookingId, UUID.randomUUID(), NOW.minusSeconds(1));

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.findByBookingIdAndStatus(bookingId, InvitationStatus.PENDING))
                .thenReturn(List.of(overdue));
        when(invitationRepository.saveAllAndFlush(List.of(overdue))).thenReturn(List.of(overdue));
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(true);

        assertThrows(DomainConflictException.class, () -> invitationService.createInvitation(
                facilityManager(ORG_A, FAC_1), bookingId, carerId, null, null, null));
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void respondAcceptDelegatesToOrchestrationTransitionsToAcceptedSupersedesCompetingAndReplaysIdempotently() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        Invitation primary = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));
        primary.recordShiftSnapshot(SHIFT_START, SHIFT_END, "London");
        Invitation competing = pendingExpiringAt(bookingId, otherCarerId, NOW.plus(Duration.ofHours(6)));

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(invitationRepository.findById(primary.getId())).thenReturn(Optional.of(primary));
        when(invitationRepository.findById(competing.getId())).thenReturn(Optional.of(competing));
        when(idempotencyRecordRepository.findById("resp-acc-1")).thenReturn(Optional.empty());
        when(invitationRepository.saveAndFlush(primary)).thenReturn(primary);
        when(invitationRepository.saveAndFlush(competing)).thenReturn(competing);
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(competing));
        when(idempotencyRecordRepository.saveAndFlush(any(InvitationIdempotencyRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        Invitation accepted = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), primary.getId(), InvitationDecision.ACCEPT, "Happy to cover", "resp-acc-1");

        assertEquals(InvitationStatus.ACCEPTED, accepted.getStatus());
        assertEquals(NOW, accepted.getRespondedAt());
        assertEquals("Happy to cover", accepted.getResponseReason());
        assertEquals(InvitationStatus.SUPERSEDED, competing.getStatus());
        assertTrue(competing.isLockReleasePending());

        // Finding 1: accepting makes at most 1 inline lock release (own invitation); superseded competitors
        // leave lockReleasePending=true for the background job instead of blocking the carer's request.
        verify(bookingLockClient, times(1)).releaseLock(primary.getId(), bookingId, carerId);
        verify(bookingLockClient, never()).releaseLock(competing.getId(), bookingId, otherCarerId);

        String expectedKey = InvitationService.deriveOrchestratorAcceptKey(primary.getId(), "resp-acc-1");
        verify(orchestrationClient).assignCarer(bookingId, carerId, expectedKey);

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(2)).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), any(), events.capture());
        InvitationAccepted acceptedEvent = assertInstanceOf(InvitationAccepted.class, events.getAllValues().getFirst());
        assertEquals(primary.getId(), acceptedEvent.getInvitationId());
        assertEquals("carer-sub-1", acceptedEvent.getActorId());
        InvitationSuperseded supersededEvent = assertInstanceOf(InvitationSuperseded.class, events.getAllValues().getLast());
        assertEquals(competing.getId(), supersededEvent.getInvitationId());
        assertEquals(InvitationSupersedeReason.SHIFT_BOOKED, supersededEvent.getReasonCode());

        // Capture saved idempotency record and verify replay returns ACCEPTED without re-calling orchestration
        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        when(idempotencyRecordRepository.findById("resp-acc-1")).thenReturn(Optional.of(recordCaptor.getValue()));

        Invitation replayed = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), primary.getId(), InvitationDecision.ACCEPT, "Happy to cover", "resp-acc-1");
        assertEquals(InvitationStatus.ACCEPTED, replayed.getStatus());
        verify(orchestrationClient, times(1)).assignCarer(any(), any(), any());
    }

    @Test
    void respondAcceptLeavesInvitationPendingWhenOrchestrationRejectsOrIsUnknown() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation pending = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(invitationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        doThrow(new DownstreamServiceException("Overlap", 409, false, ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP, null))
                .when(orchestrationClient).assignCarer(eq(bookingId), eq(carerId), any());

        DownstreamServiceException conflict = assertThrows(DownstreamServiceException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(409, conflict.getStatusCode());
        assertEquals(ConflictReasonCodes.CARER_UNAVAILABLE_OVERLAP, conflict.getReasonCode());
        assertEquals(InvitationStatus.PENDING, pending.getStatus());
        verifyNoInteractions(kafkaTemplate);

        doThrow(new DownstreamServiceException("Unknown", 500, true, null, null))
                .when(orchestrationClient).assignCarer(eq(bookingId), eq(carerId), any());
        DownstreamServiceException unknown = assertThrows(DownstreamServiceException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.ACCEPT, null, null));
        assertTrue(unknown.isUnknownOutcome());
        assertEquals(InvitationStatus.PENDING, pending.getStatus());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void respondAcceptSurfacesUnknownOutcomeIfPostAssignmentCommitFails() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID invId = UUID.randomUUID();

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        // Return a fresh PENDING instance per reload, mirroring a rolled-back DB transaction
        when(invitationRepository.findById(invId)).thenAnswer(inv -> Optional.of(new Invitation(
                invId, ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), "Msg", List.of(), NOW.plus(Duration.ofHours(6)),
                "fm-sub-1", NOW.minus(Duration.ofDays(1)))));
        when(invitationRepository.saveAndFlush(any(Invitation.class)))
                .thenThrow(new OptimisticLockingFailureException("race"));

        DownstreamServiceException ex = assertThrows(DownstreamServiceException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), invId, InvitationDecision.ACCEPT, null, null));
        assertEquals(500, ex.getStatusCode());
        assertTrue(ex.isUnknownOutcome());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void respondAcceptReplaysWinnerIfConcurrentDuplicateKeyHitsOptimisticLockOnCommit() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation acceptedWinner = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));
        acceptedWinner.setStatus(InvitationStatus.ACCEPTED);

        Invitation probe = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(openBooking(bookingId, SHIFT_START, SHIFT_END));
        when(invitationRepository.findById(probe.getId())).thenReturn(Optional.of(probe));
        when(idempotencyRecordRepository.findById("dup-opt-key")).thenReturn(Optional.empty());
        when(invitationRepository.saveAndFlush(probe)).thenReturn(probe);
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(List.of());
        when(idempotencyRecordRepository.saveAndFlush(any(InvitationIdempotencyRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), probe.getId(), InvitationDecision.ACCEPT, null, "dup-opt-key");
        ArgumentCaptor<InvitationIdempotencyRecord> captor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(captor.capture());
        InvitationIdempotencyRecord winningRecord = captor.getValue();

        probe.setStatus(InvitationStatus.PENDING);
        when(idempotencyRecordRepository.findById("dup-opt-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winningRecord));
        when(invitationRepository.findById(probe.getId()))
                .thenReturn(Optional.of(probe))
                .thenReturn(Optional.of(probe))
                .thenReturn(Optional.of(acceptedWinner));
        when(invitationRepository.saveAndFlush(probe)).thenThrow(new OptimisticLockingFailureException("race"));

        Invitation replayed = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), probe.getId(), InvitationDecision.ACCEPT, null, "dup-opt-key");
        assertEquals(InvitationStatus.ACCEPTED, replayed.getStatus());
    }

    @Test
    void respondAcceptWithdrawsAndRejectsWhenShiftTermsChangedBeforeKafkaEventDelivered() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation pending = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));
        pending.recordShiftSnapshot(SHIFT_START, SHIFT_END, "London");

        // Rate dropped from 35.00 to 12.00 and location changed to Manchester
        BookingSummary worsened = new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END,
                "RN", new BigDecimal("12.00"), "Manchester", 53.48, -2.24, List.of("BLS"), "OPEN", null);
        when(invitationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(worsened);
        when(invitationRepository.saveAndFlush(pending)).thenReturn(pending);

        DomainConflictException ex = assertThrows(DomainConflictException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(ConflictReasonCodes.INVITATION_NOT_PENDING, ex.getReasonCode());
        assertEquals(InvitationStatus.WITHDRAWN, pending.getStatus());
        assertEquals(InvitationService.REASON_SHIFT_TERMS_MODIFIED, pending.getResponseReason());
        verifyNoInteractions(orchestrationClient);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(pending.getId().toString()), any(InvitationWithdrawn.class));
    }

    @Test
    void respondAcceptDelegatesToOrchestrationWhenCarerBookingLookupReturns403ForTakenShift() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation pending = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));

        when(invitationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(bookingLookupClient.getBooking(bookingId))
                .thenThrow(new DownstreamServiceException("Forbidden", 403, false, null, null));
        doThrow(new DownstreamServiceException("Not open", 409, false, ConflictReasonCodes.SHIFT_NOT_OPEN, null))
                .when(orchestrationClient).assignCarer(eq(bookingId), eq(carerId), any());

        DownstreamServiceException ex = assertThrows(DownstreamServiceException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(409, ex.getStatusCode());
        assertEquals(ConflictReasonCodes.SHIFT_NOT_OPEN, ex.getReasonCode());
    }

    @Test
    void respondAcceptReconcilesToAcceptedWhenBookingAlreadyBookedForThisCarerAndSurvivesConcurrentWithdraw() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // Case 1 (Finding 5 + Finding 7): shift already BOOKED for this carer WITH committed block -> reconciles directly
        Invitation directBooked = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));
        BookingSummary alreadyMine = new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END,
                "RN", new BigDecimal("35.00"), "London", 51.5074, -0.1278, List.of("BLS"), "BOOKED", carerId);
        when(invitationRepository.findById(directBooked.getId())).thenReturn(Optional.of(directBooked));
        when(bookingLookupClient.getBooking(bookingId)).thenReturn(alreadyMine);
        when(carerLookupClient.getAvailabilityBlocks(carerId))
                .thenReturn(List.of(new AvailabilityBlockSummary(
                        UUID.randomUUID(), carerId, bookingId, SHIFT_START, SHIFT_END)));
        when(invitationRepository.saveAndFlush(directBooked)).thenReturn(directBooked);
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(List.of());

        Invitation reconciled = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), directBooked.getId(), InvitationDecision.ACCEPT, null, null);
        assertEquals(InvitationStatus.ACCEPTED, reconciled.getStatus());
        verifyNoInteractions(orchestrationClient);

        // Case 1b (Finding 7 pre-orchestration): BOOKED for this carer WITHOUT availability block -> continues to orchestration
        UUID halfBookedId = UUID.randomUUID();
        Invitation halfBookedInv = pendingExpiringAt(halfBookedId, carerId, NOW.plus(Duration.ofHours(6)));
        BookingSummary halfBooked = new BookingSummary(
                halfBookedId, ORG_A, FAC_1, SHIFT_START, SHIFT_END,
                "RN", new BigDecimal("35.00"), "London", 51.5074, -0.1278, List.of("BLS"), "BOOKED", carerId);
        when(invitationRepository.findById(halfBookedInv.getId())).thenReturn(Optional.of(halfBookedInv));
        when(bookingLookupClient.getBooking(halfBookedId)).thenReturn(halfBooked);
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.saveAndFlush(halfBookedInv)).thenReturn(halfBookedInv);
        when(invitationRepository.findByBookingIdAndStatusIn(halfBookedId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(List.of());

        Invitation completedViaOrch = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), halfBookedInv.getId(), InvitationDecision.ACCEPT, null, "retry-half-1");
        assertEquals(InvitationStatus.ACCEPTED, completedViaOrch.getStatus());
        verify(orchestrationClient).assignCarer(
                halfBookedId, carerId, InvitationService.deriveOrchestratorAcceptKey(halfBookedInv.getId(), "retry-half-1"));

        // Case 1c (Finding 7 post-orchestration): orchestrator returns 409 SHIFT_NOT_OPEN, booking is BOOKED for this
        // carer WITHOUT an availability block -> surfaces 500 outcome=UNKNOWN and keeps invitation PENDING
        UUID unsettledId = UUID.randomUUID();
        Invitation unsettledInv = pendingExpiringAt(unsettledId, carerId, NOW.plus(Duration.ofHours(6)));
        BookingSummary unsettledBooked = new BookingSummary(
                unsettledId, ORG_A, FAC_1, SHIFT_START, SHIFT_END,
                "RN", new BigDecimal("35.00"), "London", 51.5074, -0.1278, List.of("BLS"), "BOOKED", carerId);
        when(invitationRepository.findById(unsettledInv.getId())).thenReturn(Optional.of(unsettledInv));
        when(bookingLookupClient.getBooking(unsettledId))
                .thenReturn(openBooking(unsettledId, SHIFT_START, SHIFT_END), unsettledBooked);
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        doThrow(new DownstreamServiceException("Not open", 409, false, ConflictReasonCodes.SHIFT_NOT_OPEN, null))
                .when(orchestrationClient).assignCarer(eq(unsettledId), eq(carerId), any());

        DownstreamServiceException unknownUnsettled = assertThrows(DownstreamServiceException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), unsettledInv.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(500, unknownUnsettled.getStatusCode());
        assertTrue(unknownUnsettled.isUnknownOutcome());
        assertEquals(InvitationStatus.PENDING, unsettledInv.getStatus());

        // Case 1d (Finding 8): DB failure during post-accept superseding does not fail the committed accept
        UUID supersedeFailBookingId = UUID.randomUUID();
        Invitation supersedeFailInv = pendingExpiringAt(supersedeFailBookingId, carerId, NOW.plus(Duration.ofHours(6)));
        when(invitationRepository.findById(supersedeFailInv.getId())).thenReturn(Optional.of(supersedeFailInv));
        when(bookingLookupClient.getBooking(supersedeFailBookingId))
                .thenReturn(openBooking(supersedeFailBookingId, SHIFT_START, SHIFT_END));
        when(invitationRepository.saveAndFlush(supersedeFailInv)).thenReturn(supersedeFailInv);
        when(invitationRepository.findByBookingIdAndStatusIn(supersedeFailBookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("lock timeout"));

        Invitation stillAccepted = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), supersedeFailInv.getId(), InvitationDecision.ACCEPT, null, null);
        assertEquals(InvitationStatus.ACCEPTED, stillAccepted.getStatus());

        // Case 2 (Finding 4): concurrent withdraw mutated status while orchestration succeeded -> still commits ACCEPTED
        UUID bookingId2 = UUID.randomUUID();
        Invitation pending2 = pendingExpiringAt(bookingId2, carerId, NOW.plus(Duration.ofHours(6)));
        Invitation withdrawnMidFlight = pendingExpiringAt(bookingId2, carerId, NOW.plus(Duration.ofHours(6)));
        withdrawnMidFlight.setStatus(InvitationStatus.WITHDRAWN);
        when(bookingLookupClient.getBooking(bookingId2)).thenReturn(openBooking(bookingId2, SHIFT_START, SHIFT_END));
        when(invitationRepository.findById(pending2.getId()))
                .thenReturn(Optional.of(pending2))
                .thenReturn(Optional.of(withdrawnMidFlight));
        when(invitationRepository.saveAndFlush(withdrawnMidFlight)).thenReturn(withdrawnMidFlight);
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId2, InvitationStatus.ACTIVE_STATUSES)).thenReturn(List.of());

        Invitation recovered = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), pending2.getId(), InvitationDecision.ACCEPT, null, null);
        assertEquals(InvitationStatus.ACCEPTED, recovered.getStatus());
    }

    @Test
    void staleBookingEventsOlderThanInvitationCreatedAtDoNotSupersedeOrWithdrawIt() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation newer = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6))); // createdAt = NOW - 1d
        Instant olderEventTime = newer.getCreatedAt().minusSeconds(60);

        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(newer));

        assertEquals(0, invitationService.supersedePendingInvitationsForBookedShift(bookingId, UUID.randomUUID(), olderEventTime));
        assertEquals(0, invitationService.withdrawPendingInvitationsForCancelledBooking(bookingId, olderEventTime));
        BookingChanges changes = new BookingChanges();
        changes.setLocation("Manchester");
        assertEquals(0, invitationService.withdrawPendingInvitationsForMaterialModification(bookingId, changes, olderEventTime));

        assertEquals(InvitationStatus.PENDING, newer.getStatus());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void respondDeclineTransitionsStoresReasonPublishesPiiFreeEventAndRejectsKeyMismatch() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation pending = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));

        when(invitationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(idempotencyRecordRepository.findById("resp-dec-1")).thenReturn(Optional.empty());
        when(invitationRepository.saveAndFlush(pending)).thenReturn(pending);
        when(idempotencyRecordRepository.saveAndFlush(any(InvitationIdempotencyRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        Invitation declined = invitationService.respondToInvitation(
                carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.DECLINE, "Childcare", "resp-dec-1");

        assertEquals(InvitationStatus.DECLINED, declined.getStatus());
        assertEquals("Childcare", declined.getResponseReason());
        verifyNoInteractions(orchestrationClient);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(pending.getId().toString()), eventCaptor.capture());
        InvitationDeclined event = assertInstanceOf(InvitationDeclined.class, eventCaptor.getValue());
        assertEquals(pending.getId(), event.getInvitationId());
        assertEquals(NOW, event.getRespondedAt());

        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        when(idempotencyRecordRepository.findById("resp-dec-1")).thenReturn(Optional.of(recordCaptor.getValue()));

        // Reusing key for ACCEPT fails with 409 conflict
        assertThrows(DomainConflictException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), pending.getId(), InvitationDecision.ACCEPT, null, "resp-dec-1"));
    }

    @Test
    void respondGuardsOwnershipTerminalStatesAndExpiresOverduePendingInvitation() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID otherCarerId = UUID.randomUUID();
        Invitation overdue = pendingExpiringAt(bookingId, carerId, NOW);

        // Wrong role / wrong carer / wrong org -> 403
        assertThrows(DomainForbiddenException.class, () ->
                invitationService.respondToInvitation(
                        facilityManager(ORG_A, FAC_1), overdue.getId(), InvitationDecision.ACCEPT, null, null));

        when(invitationRepository.findById(overdue.getId())).thenReturn(Optional.of(overdue));
        assertThrows(DomainForbiddenException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, otherCarerId), overdue.getId(), InvitationDecision.ACCEPT, null, null));
        assertThrows(DomainForbiddenException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_B, carerId), overdue.getId(), InvitationDecision.ACCEPT, null, null));

        // Overdue PENDING commits EXPIRED, emits InvitationExpired, and throws 409 INVITATION_EXPIRED
        when(invitationRepository.saveAndFlush(overdue)).thenReturn(overdue);
        DomainConflictException expiredEx = assertThrows(DomainConflictException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), overdue.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(ConflictReasonCodes.INVITATION_EXPIRED, expiredEx.getReasonCode());
        assertEquals(InvitationStatus.EXPIRED, overdue.getStatus());
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(overdue.getId().toString()), any(InvitationExpired.class));

        // Already WITHDRAWN -> 409 INVITATION_NOT_PENDING
        Invitation withdrawn = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(4)));
        withdrawn.setStatus(InvitationStatus.WITHDRAWN);
        when(invitationRepository.findById(withdrawn.getId())).thenReturn(Optional.of(withdrawn));
        DomainConflictException notPending = assertThrows(DomainConflictException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), withdrawn.getId(), InvitationDecision.DECLINE, null, null));
        assertEquals(ConflictReasonCodes.INVITATION_NOT_PENDING, notPending.getReasonCode());
    }

    @Test
    void withdrawInvitationTransitionsPublishesWithdrawnReplaysIdempotentlyAndEnforcesScope() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation pending = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(6)));

        when(invitationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));
        when(idempotencyRecordRepository.findById("wd-key-1")).thenReturn(Optional.empty());
        when(invitationRepository.saveAndFlush(pending)).thenReturn(pending);
        when(idempotencyRecordRepository.saveAndFlush(any(InvitationIdempotencyRecord.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // Wrong facility & carer role rejected
        assertThrows(DomainForbiddenException.class, () ->
                invitationService.withdrawInvitation(carerPrincipal(ORG_A, carerId), pending.getId(), "nope", null));
        assertThrows(DomainForbiddenException.class, () ->
                invitationService.withdrawInvitation(facilityManager(ORG_A, FAC_2), pending.getId(), "nope", null));

        Invitation withdrawn = invitationService.withdrawInvitation(
                facilityManager(ORG_A, FAC_1), pending.getId(), "Filled internally", "wd-key-1");
        assertEquals(InvitationStatus.WITHDRAWN, withdrawn.getStatus());
        assertEquals("Filled internally", withdrawn.getResponseReason());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(pending.getId().toString()), eventCaptor.capture());
        InvitationWithdrawn event = assertInstanceOf(InvitationWithdrawn.class, eventCaptor.getValue());
        assertEquals(InvitationWithdrawalReason.FACILITY_WITHDRAWN, event.getReasonCode());
        assertEquals("fm-sub-1", event.getActorId());

        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        when(idempotencyRecordRepository.findById("wd-key-1")).thenReturn(Optional.of(recordCaptor.getValue()));

        Invitation replayed = invitationService.withdrawInvitation(
                facilityManager(ORG_A, FAC_1), pending.getId(), "Filled internally", "wd-key-1");
        assertEquals(InvitationStatus.WITHDRAWN, replayed.getStatus());
        verify(kafkaTemplate, times(1)).send(any(), any(), any());
    }

    @Test
    void scheduledExpiryBatchTransitionsOverdueAndSkipsOptimisticLockRace() {
        UUID bookingId = UUID.randomUUID();
        Invitation overdue1 = pendingExpiringAt(bookingId, UUID.randomUUID(), NOW.minusSeconds(10));
        Invitation overdue2 = pendingExpiringAt(bookingId, UUID.randomUUID(), NOW);

        when(invitationRepository.findByStatusAndExpiresAtLessThanEqual(InvitationStatus.PENDING, NOW))
                .thenReturn(List.of(overdue1, overdue2));
        when(invitationRepository.findById(overdue1.getId())).thenReturn(Optional.of(overdue1));
        when(invitationRepository.findById(overdue2.getId())).thenReturn(Optional.of(overdue2));
        when(invitationRepository.saveAndFlush(overdue1)).thenThrow(new OptimisticLockingFailureException("race"));
        when(invitationRepository.saveAndFlush(overdue2)).thenReturn(overdue2);

        int count = invitationService.expireOverdueInvitationsBatch();

        assertEquals(1, count);
        assertEquals(InvitationStatus.EXPIRED, overdue2.getStatus());
        verify(kafkaTemplate, times(1)).send(
                eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(overdue2.getId().toString()), any(InvitationExpired.class));
    }

    @Test
    void bookingLifecycleHandlersSupersedeOnBookWithdrawOnCancelAndEvaluateMaterialModifications() {
        UUID bookingId = UUID.randomUUID();
        UUID winnerCarer = UUID.randomUUID();
        UUID otherCarer = UUID.randomUUID();

        // 1. BookingBooked supersedes competing pending invitations (without inline lock HTTP calls) and skips winning carer
        Invitation winnerInv = pendingExpiringAt(bookingId, winnerCarer, NOW.plus(Duration.ofHours(6)));
        Invitation competingInv = pendingExpiringAt(bookingId, otherCarer, NOW.plus(Duration.ofHours(6)));
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(winnerInv, competingInv));
        when(invitationRepository.findById(competingInv.getId())).thenReturn(Optional.of(competingInv));
        when(invitationRepository.saveAndFlush(competingInv)).thenReturn(competingInv);

        int superseded = invitationService.supersedePendingInvitationsForBookedShift(bookingId, winnerCarer);
        assertEquals(1, superseded);
        assertEquals(InvitationStatus.PENDING, winnerInv.getStatus());
        assertEquals(InvitationStatus.SUPERSEDED, competingInv.getStatus());
        assertTrue(competingInv.isLockReleasePending());
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(competingInv.getId().toString()), any(InvitationSuperseded.class));
        verify(bookingLockClient, never()).releaseLock(competingInv.getId(), bookingId, otherCarer);

        // 2. BookingCancelled withdraws all pending invitations (without inline lock HTTP calls)
        reset(kafkaTemplate);
        Invitation cancelTarget = pendingExpiringAt(bookingId, otherCarer, NOW.plus(Duration.ofHours(6)));
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(cancelTarget));
        when(invitationRepository.findById(cancelTarget.getId())).thenReturn(Optional.of(cancelTarget));
        when(invitationRepository.saveAndFlush(cancelTarget)).thenReturn(cancelTarget);

        int cancelled = invitationService.withdrawPendingInvitationsForCancelledBooking(bookingId);
        assertEquals(1, cancelled);
        assertEquals(InvitationStatus.WITHDRAWN, cancelTarget.getStatus());
        assertTrue(cancelTarget.isLockReleasePending());
        assertEquals(InvitationService.REASON_BOOKING_CANCELLED, cancelTarget.getResponseReason());
        ArgumentCaptor<Object> cancelEvent = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(cancelTarget.getId().toString()), cancelEvent.capture());
        assertEquals(InvitationWithdrawalReason.BOOKING_CANCELLED,
                assertInstanceOf(InvitationWithdrawn.class, cancelEvent.getValue()).getReasonCode());
        verify(bookingLockClient, never()).releaseLock(cancelTarget.getId(), bookingId, otherCarer);

        // 3. BookingModified: non-material notes and higher hourlyRate leave PENDING untouched
        reset(kafkaTemplate);
        Invitation modTarget = pendingExpiringAt(bookingId, otherCarer, NOW.plus(Duration.ofHours(6))); // offered 35.00
        BookingChanges notesOnly = new BookingChanges();
        notesOnly.setSpecialRequirements("Updated ward entry code");
        assertEquals(0, invitationService.withdrawPendingInvitationsForMaterialModification(bookingId, notesOnly));

        BookingChanges rateIncrease = new BookingChanges();
        rateIncrease.setHourlyRate(new BigDecimal("40.00"));
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(modTarget));
        assertEquals(0, invitationService.withdrawPendingInvitationsForMaterialModification(bookingId, rateIncrease));
        assertEquals(InvitationStatus.PENDING, modTarget.getStatus());
        verifyNoInteractions(kafkaTemplate);

        // 4. BookingModified: lower hourlyRate than offered withdraws PENDING with SHIFT_TERMS_MODIFIED and releases lock
        BookingChanges rateDrop = new BookingChanges();
        rateDrop.setHourlyRate(new BigDecimal("32.00"));
        when(invitationRepository.findById(modTarget.getId())).thenReturn(Optional.of(modTarget));
        when(invitationRepository.saveAndFlush(modTarget)).thenReturn(modTarget);

        int withdrawnMod = invitationService.withdrawPendingInvitationsForMaterialModification(bookingId, rateDrop);
        assertEquals(1, withdrawnMod);
        assertEquals(InvitationStatus.WITHDRAWN, modTarget.getStatus());
        assertEquals(InvitationService.REASON_SHIFT_TERMS_MODIFIED, modTarget.getResponseReason());
        ArgumentCaptor<Object> modEvent = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(modTarget.getId().toString()), modEvent.capture());
        assertEquals(InvitationWithdrawalReason.SHIFT_TERMS_MODIFIED,
                assertInstanceOf(InvitationWithdrawn.class, modEvent.getValue()).getReasonCode());
        verify(bookingLockClient).releaseLock(modTarget.getId(), bookingId, otherCarer);
    }

    @Test
    void createInvitationOnHeldShiftCleansUpPreparingOnCarersWaitingAndSucceedsWithDeclineWaiting() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);
        BookingSummary heldBooking = new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END, "RN", new BigDecimal("38.50"),
                "London", 51.5074, -0.1278, List.of("BLS"), "HELD", null, 4L);

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(heldBooking);
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        stubSaveAndFindById();

        // 1. declineWaiting=false -> booking-service refuses with 409 CARERS_WAITING; PREPARING + idempotency key deleted
        doThrow(new DownstreamServiceException("Carers waiting", 409, false, ConflictReasonCodes.CARERS_WAITING, null))
                .when(bookingLockClient).acquireLock(any(), eq(bookingId), eq(carerId), any(), eq(4L), eq(false));

        DownstreamServiceException refusal = assertThrows(DownstreamServiceException.class, () ->
                invitationService.createInvitation(fm, bookingId, carerId, null, null, false, "held-key-1"));
        assertEquals(409, refusal.getStatusCode());
        assertEquals(ConflictReasonCodes.CARERS_WAITING, refusal.getReasonCode());
        verify(idempotencyRecordRepository).deleteByInvitationId(any());
        verify(invitationRepository).delete(any(Invitation.class));
        verifyNoInteractions(kafkaTemplate);

        // 2. declineWaiting=true -> booking-service accepts lock, promotes PREPARING -> PENDING, emits InvitationCreated
        doNothing().when(bookingLockClient).acquireLock(any(), eq(bookingId), eq(carerId), any(), eq(4L), eq(true));
        Invitation created = invitationService.createInvitation(
                fm, bookingId, carerId, null, null, true, "held-key-2");
        assertEquals(InvitationStatus.PENDING, created.getStatus());
        assertTrue(created.isLockSynced());
        assertEquals(4L, created.effectiveShiftTermsVersion());
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(created.getId().toString()), any(InvitationCreated.class));
    }

    @Test
    void createInvitationResumesPreparingOnIdempotentRetryAndAbortsWithLockReleaseOnResumed4xx() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);
        BookingSummary bookingV5 = new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END, "RN", new BigDecimal("38.50"),
                "London", 51.5074, -0.1278, List.of("BLS"), "OPEN", null, 5L);

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(bookingV5);
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        when(idempotencyRecordRepository.findById("uncertain-key")).thenReturn(Optional.empty());
        stubSaveAndFindById();

        // Attempt 1: uncertain 500 from booking-service leaves PREPARING row + idempotency record intact
        doThrow(new DownstreamServiceException("Lock outcome unknown", 500, true, null, null))
                .when(bookingLockClient).acquireLock(any(), eq(bookingId), eq(carerId), any(), eq(5L), eq(false));

        DownstreamServiceException uncertain = assertThrows(DownstreamServiceException.class, () ->
                invitationService.createInvitation(fm, bookingId, carerId, "Hi", null, false, "uncertain-key"));
        assertTrue(uncertain.isUnknownOutcome());
        verify(invitationRepository, never()).delete(any());
        verify(idempotencyRecordRepository, never()).deleteByInvitationId(any());
        verifyNoInteractions(kafkaTemplate);

        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        InvitationIdempotencyRecord savedRecord = recordCaptor.getValue();
        when(idempotencyRecordRepository.findById("uncertain-key")).thenReturn(Optional.of(savedRecord));

        // Attempt 2 (resumed): booking-service now returns 409 SHIFT_TERMS_CHANGED -> must ABORT + release lock
        doThrow(new DownstreamServiceException("Shift changed", 409, false, ConflictReasonCodes.SHIFT_TERMS_CHANGED, null))
                .when(bookingLockClient).acquireLock(eq(savedRecord.getInvitationId()), eq(bookingId), eq(carerId), any(), eq(5L), eq(false));

        DownstreamServiceException termsChanged = assertThrows(DownstreamServiceException.class, () ->
                invitationService.createInvitation(fm, bookingId, carerId, "Hi", null, false, "uncertain-key"));
        assertEquals(ConflictReasonCodes.SHIFT_TERMS_CHANGED, termsChanged.getReasonCode());

        // Preflight booking/carer lookup was NOT repeated on resume; ABORTED row is deleted once release succeeds
        verify(bookingLookupClient, times(1)).getBooking(bookingId);
        verify(idempotencyRecordRepository).deleteByInvitationId(savedRecord.getInvitationId());
        verify(bookingLockClient).releaseLock(savedRecord.getInvitationId(), bookingId, carerId);
        verify(invitationRepository).delete(argThat(inv -> inv.getId().equals(savedRecord.getInvitationId())));
    }

    @Test
    void preparingAndAbortedInvitationsAreHiddenFromAllPublicReadsAndActions() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation preparing = Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), 1L, null, List.of(), NOW.plus(Duration.ofHours(6)), "fm-sub-1", NOW);
        Invitation aborted = Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), 1L, null, List.of(), NOW.plus(Duration.ofHours(6)), "fm-sub-1", NOW);
        aborted.setStatus(InvitationStatus.ABORTED);

        when(invitationRepository.findById(preparing.getId())).thenReturn(Optional.of(preparing));
        when(invitationRepository.findById(aborted.getId())).thenReturn(Optional.of(aborted));

        assertThrows(ResourceNotFoundException.class, () ->
                invitationService.getInvitation(facilityManager(ORG_A, FAC_1), preparing.getId()));
        assertThrows(ResourceNotFoundException.class, () ->
                invitationService.getInvitation(carerPrincipal(ORG_A, carerId), aborted.getId()));
        assertThrows(ResourceNotFoundException.class, () ->
                invitationService.respondToInvitation(carerPrincipal(ORG_A, carerId), preparing.getId(), InvitationDecision.ACCEPT, null, null));
        assertThrows(ResourceNotFoundException.class, () ->
                invitationService.withdrawInvitation(facilityManager(ORG_A, FAC_1), preparing.getId(), "cancel", null));

        // Explicit filter on internal statuses returns 400 validation error
        assertThrows(DomainValidationException.class, () ->
                invitationService.listCarerInvitations(carerPrincipal(ORG_A, carerId), carerId, InvitationStatus.PREPARING, 0, 20));
        assertThrows(DomainValidationException.class, () ->
                invitationService.listShiftInvitations(facilityManager(ORG_A, FAC_1), bookingId, InvitationStatus.ABORTED, 0, 20));
    }

    @Test
    void stuckPreparingCleanupCommitsAbortedBeforeReleasingLockAndRetriesFailedReleases() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        Invitation stuck = Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), 2L, null, List.of(), NOW.plus(Duration.ofHours(6)),
                "fm-sub-1", NOW.minusSeconds(90));

        when(invitationRepository.findByStatusAndCreatedAtLessThanEqual(
                eq(InvitationStatus.PREPARING), eq(NOW.minusSeconds(60)), any(Pageable.class)))
                .thenReturn(List.of(stuck));
        when(invitationRepository.findById(stuck.getId())).thenReturn(Optional.of(stuck));
        when(invitationRepository.saveAndFlush(stuck)).thenReturn(stuck);

        // First release attempt fails -> lockReleasePending stays true for retry
        doThrow(new DownstreamServiceException("Unavailable", 503, null))
                .when(bookingLockClient).releaseLock(stuck.getId(), bookingId, carerId);

        int cleaned = invitationService.cleanupStuckPreparingInvitationsBatch();
        assertEquals(1, cleaned);
        assertEquals(InvitationStatus.ABORTED, stuck.getStatus());
        assertTrue(stuck.isLockReleasePending());

        // Verify idempotency delete + DB transition happen BEFORE calling booking-service release
        InOrder order = inOrder(invitationRepository, idempotencyRecordRepository, bookingLockClient);
        order.verify(idempotencyRecordRepository).deleteByInvitationId(stuck.getId());
        order.verify(invitationRepository).saveAndFlush(stuck);
        order.verify(bookingLockClient).releaseLock(stuck.getId(), bookingId, carerId);

        // Retry batch succeeds once booking-service recovers and deletes the ABORTED row (Finding 2)
        doNothing().when(bookingLockClient).releaseLock(stuck.getId(), bookingId, carerId);
        when(invitationRepository.findInvitationsNeedingLockRelease(
                eq(InvitationStatus.ACTIVE_STATUSES), any(Pageable.class)))
                .thenReturn(List.of(stuck));

        int retried = invitationService.retryPendingLockReleasesBatch();
        assertEquals(1, retried);
        verify(invitationRepository).delete(stuck);
    }

    @Test
    void backfillMissingLocksSyncsUnsyncedPendingInvitationsAndStopsBatchWhenBookingServiceUnreachable() {
        UUID booking1 = UUID.randomUUID();
        UUID booking2 = UUID.randomUUID();
        UUID booking3 = UUID.randomUUID();
        UUID carer1 = UUID.randomUUID();
        UUID carer2 = UUID.randomUUID();
        UUID carer3 = UUID.randomUUID();
        Invitation inv1 = pendingExpiringAt(booking1, carer1, NOW.plus(Duration.ofHours(6)));
        Invitation inv2 = pendingExpiringAt(booking2, carer2, NOW.plus(Duration.ofHours(6)));
        Invitation inv3 = pendingExpiringAt(booking3, carer3, NOW.plus(Duration.ofHours(6)));

        when(invitationRepository.findByStatusAndLockSyncedFalseAndExpiresAtAfter(
                eq(InvitationStatus.PENDING), eq(NOW), any(Pageable.class)))
                .thenReturn(List.of(inv1, inv2, inv3));
        // Per-invitation 409 continues to next; 503 unreachable stops the batch early (Finding 1)
        doThrow(new DownstreamServiceException("Waiting", 409, false, ConflictReasonCodes.CARERS_WAITING, null))
                .when(bookingLockClient).backfillLock(inv1.getId(), booking1, carer1, inv1.getExpiresAt());
        doThrow(new DownstreamServiceException("Unavailable", 503, null))
                .when(bookingLockClient).backfillLock(inv2.getId(), booking2, carer2, inv2.getExpiresAt());

        int backfilled = invitationService.backfillMissingInvitationLocksBatch();

        assertEquals(0, backfilled);
        assertFalse(inv1.isLockSynced());
        verify(bookingLockClient, never()).backfillLock(eq(inv3.getId()), any(), any(), any());

        // When reachable, inv2 succeeds and marks lockSynced=true
        doNothing().when(bookingLockClient).backfillLock(inv2.getId(), booking2, carer2, inv2.getExpiresAt());
        when(invitationRepository.findByStatusAndLockSyncedFalseAndExpiresAtAfter(
                eq(InvitationStatus.PENDING), eq(NOW), any(Pageable.class)))
                .thenReturn(List.of(inv2));
        when(invitationRepository.findById(inv2.getId())).thenReturn(Optional.of(inv2));
        when(invitationRepository.saveAndFlush(inv2)).thenReturn(inv2);

        assertEquals(1, invitationService.backfillMissingInvitationLocksBatch());
        assertTrue(inv2.isLockSynced());
    }

    @Test
    void retryPendingReleasesClearsLockSyncedForOldInstanceEndingsAndStopsEarlyOnOutage() {
        UUID booking1 = UUID.randomUUID();
        UUID booking2 = UUID.randomUUID();
        UUID carer1 = UUID.randomUUID();
        UUID carer2 = UUID.randomUUID();

        // Finding 2: ended by an old instance (lockReleasePending=false, lockSynced=true)
        Invitation endedByOldInstance = pendingExpiringAt(booking1, carer1, NOW.plus(Duration.ofHours(6)));
        endedByOldInstance.setStatus(InvitationStatus.DECLINED);
        endedByOldInstance.setLockSynced(true);
        endedByOldInstance.setLockReleasePending(false);

        Invitation secondPending = pendingExpiringAt(booking2, carer2, NOW.plus(Duration.ofHours(6)));
        secondPending.setStatus(InvitationStatus.WITHDRAWN);
        secondPending.setLockReleasePending(true);

        when(invitationRepository.findInvitationsNeedingLockRelease(
                eq(InvitationStatus.ACTIVE_STATUSES), any(Pageable.class)))
                .thenReturn(List.of(endedByOldInstance, secondPending));
        when(invitationRepository.findById(endedByOldInstance.getId())).thenReturn(Optional.of(endedByOldInstance));
        when(invitationRepository.saveAndFlush(endedByOldInstance)).thenReturn(endedByOldInstance);
        doNothing().when(bookingLockClient).releaseLock(endedByOldInstance.getId(), booking1, carer1);
        doThrow(new DownstreamServiceException("Unavailable", 503, null))
                .when(bookingLockClient).releaseLock(secondPending.getId(), booking2, carer2);

        int released = invitationService.retryPendingLockReleasesBatch();
        assertEquals(1, released);
        assertFalse(endedByOldInstance.isLockSynced());
        assertFalse(endedByOldInstance.isLockReleasePending());

        // Finding 1: when first item hits 503, batch stops immediately without trying later items
        reset(bookingLockClient);
        doThrow(new DownstreamServiceException("Unavailable", 503, null))
                .when(bookingLockClient).releaseLock(endedByOldInstance.getId(), booking1, carer1);
        assertEquals(0, invitationService.retryPendingLockReleasesBatch());
        verify(bookingLockClient, never()).releaseLock(secondPending.getId(), booking2, carer2);
    }

    @Test
    void createFingerprintMatchesPreUpgradeStoredFormatAndSeparatesDeclineWaitingTrue() throws Exception {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);
        Invitation existing = pendingExpiringAt(bookingId, carerId, NOW.plus(Duration.ofHours(12)));

        // Compute the exact pre-upgrade fingerprint format (without declineWaiting suffix)
        String legacyCanonical = ORG_A + "|" + bookingId + "|" + carerId + "|Hello|";
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        String legacyFingerprint = "CREATE:" + java.util.HexFormat.of().formatHex(
                digest.digest(legacyCanonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        InvitationIdempotencyRecord legacyRecord = new InvitationIdempotencyRecord(
                "legacy-key-1", "CREATE", existing.getId(), legacyFingerprint, NOW.minusSeconds(60));
        when(idempotencyRecordRepository.findById("legacy-key-1")).thenReturn(Optional.of(legacyRecord));
        when(invitationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        // Finding 3: retrying with declineWaiting=false replays seamlessly
        Invitation replayed = invitationService.createInvitation(
                fm, bookingId, carerId, "Hello", null, false, "legacy-key-1");
        assertEquals(existing.getId(), replayed.getId());

        // Retrying the same key with declineWaiting=true is rejected as a parameter mismatch
        assertThrows(DomainConflictException.class, () -> invitationService.createInvitation(
                fm, bookingId, carerId, "Hello", null, true, "legacy-key-1"));
    }

    @Test
    void tryAgainShortlyCleansUpFirstAttemptButPreservesResumedPreparingRegardlessOfHttpStatus() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        SanitasPrincipal fm = facilityManager(ORG_A, FAC_1);
        BookingSummary bookingV3 = new BookingSummary(
                bookingId, ORG_A, FAC_1, SHIFT_START, SHIFT_END, "RN", new BigDecimal("38.50"),
                "London", 51.5074, -0.1278, List.of("BLS"), "HELD", null, 3L);

        when(bookingLookupClient.getBooking(bookingId)).thenReturn(bookingV3);
        when(carerLookupClient.getCarer(carerId)).thenReturn(eligibleCarer(carerId));
        when(carerLookupClient.getAvailabilityBlocks(carerId)).thenReturn(List.of());
        when(invitationRepository.existsByBookingIdAndCarerIdAndStatusIn(bookingId, carerId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(false);
        when(invitationRepository.countByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES)).thenReturn(0L);
        when(idempotencyRecordRepository.findById(anyString())).thenReturn(Optional.empty());
        stubSaveAndFindById();

        // 1. First attempt gets 409 TRY_AGAIN_SHORTLY -> cleans up PREPARING + idempotency record
        doThrow(new DownstreamServiceException("Reserving", 409, false, ConflictReasonCodes.TRY_AGAIN_SHORTLY, null))
                .when(bookingLockClient).acquireLock(any(), eq(bookingId), eq(carerId), any(), eq(3L), eq(true));
        DownstreamServiceException firstRefusal = assertThrows(DownstreamServiceException.class, () ->
                invitationService.createInvitation(fm, bookingId, carerId, null, null, true, "try-first-1"));
        assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, firstRefusal.getReasonCode());
        verify(invitationRepository).delete(any(Invitation.class));
        verify(idempotencyRecordRepository).deleteByInvitationId(any());

        // 2. Resumed attempt gets 409 or 503 TRY_AGAIN_SHORTLY -> keeps PREPARING + key, does NOT release lock (Finding 4)
        reset(idempotencyRecordRepository, bookingLockClient);
        when(idempotencyRecordRepository.findById("try-resumed-1")).thenReturn(Optional.empty());
        doThrow(new DownstreamServiceException("Uncertain", 500, true, null, null))
                .when(bookingLockClient).acquireLock(any(), eq(bookingId), eq(carerId), any(), eq(3L), eq(true));
        assertThrows(DownstreamServiceException.class, () ->
                invitationService.createInvitation(fm, bookingId, carerId, null, null, true, "try-resumed-1"));

        ArgumentCaptor<InvitationIdempotencyRecord> recordCaptor = ArgumentCaptor.forClass(InvitationIdempotencyRecord.class);
        verify(idempotencyRecordRepository).saveAndFlush(recordCaptor.capture());
        InvitationIdempotencyRecord savedRecord = recordCaptor.getValue();
        when(idempotencyRecordRepository.findById("try-resumed-1")).thenReturn(Optional.of(savedRecord));

        for (int statusCode : List.of(409, 503)) {
            doThrow(new DownstreamServiceException("Busy", statusCode, statusCode >= 500, ConflictReasonCodes.TRY_AGAIN_SHORTLY, null))
                    .when(bookingLockClient).acquireLock(eq(savedRecord.getInvitationId()), eq(bookingId), eq(carerId), any(), eq(3L), eq(true));
            DownstreamServiceException busy = assertThrows(DownstreamServiceException.class, () ->
                    invitationService.createInvitation(fm, bookingId, carerId, null, null, true, "try-resumed-1"));
            assertEquals(ConflictReasonCodes.TRY_AGAIN_SHORTLY, busy.getReasonCode());
        }

        Invitation stillPreparing = invitationRepository.findById(savedRecord.getInvitationId()).orElseThrow();
        assertEquals(InvitationStatus.PREPARING, stillPreparing.getStatus());
        verify(idempotencyRecordRepository, never()).deleteByInvitationId(savedRecord.getInvitationId());
        verify(bookingLockClient, never()).releaseLock(any(), any(), any());
    }

    @Test
    void bookingEventsAbortPreparingInvitationsWithoutEmittingEventsAndAcceptRejectsTermsVersionBump() {
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        // Finding 5a: BookingCancelled aborts a PREPARING row, deletes its idempotency key, and emits NO Kafka event
        Invitation preparing = Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, bookingId, carerId,
                new BigDecimal("35.00"), 2L, null, List.of(), NOW.plus(Duration.ofHours(6)), "fm-sub-1", NOW.minusSeconds(5));
        when(invitationRepository.findByBookingIdAndStatusIn(bookingId, InvitationStatus.ACTIVE_STATUSES))
                .thenReturn(List.of(preparing));
        when(invitationRepository.findById(preparing.getId())).thenReturn(Optional.of(preparing));
        when(invitationRepository.saveAndFlush(preparing)).thenReturn(preparing);

        assertEquals(1, invitationService.withdrawPendingInvitationsForCancelledBooking(bookingId, NOW));
        assertEquals(InvitationStatus.ABORTED, preparing.getStatus());
        assertTrue(preparing.isLockReleasePending());
        verify(idempotencyRecordRepository).deleteByInvitationId(preparing.getId());
        verifyNoInteractions(kafkaTemplate);
        verifyNoInteractions(bookingLockClient);

        // Finding 5b: ACCEPT checks termsVersion so grade/qualification/shift-type changes withdraw the invitation
        UUID booking2 = UUID.randomUUID();
        Invitation versioned = Invitation.preparing(
                UUID.randomUUID(), ORG_A, FAC_1, booking2, carerId,
                new BigDecimal("38.50"), 2L, null, List.of(), NOW.plus(Duration.ofHours(6)), "fm-sub-1", NOW.minusSeconds(60));
        versioned.setStatus(InvitationStatus.PENDING);
        versioned.recordShiftSnapshot(SHIFT_START, SHIFT_END, "London");

        // Same time, location, and pay, but termsVersion bumped from 2 -> 3 (e.g. grade/qualifications changed)
        BookingSummary gradeChangedBooking = new BookingSummary(
                booking2, ORG_A, FAC_1, SHIFT_START, SHIFT_END, "Senior RN", new BigDecimal("38.50"),
                "London", 51.5074, -0.1278, List.of("BLS", "ACLS"), "OPEN", null, 3L);
        when(invitationRepository.findById(versioned.getId())).thenReturn(Optional.of(versioned));
        when(bookingLookupClient.getBooking(booking2)).thenReturn(gradeChangedBooking);
        when(invitationRepository.saveAndFlush(versioned)).thenReturn(versioned);

        DomainConflictException ex = assertThrows(DomainConflictException.class, () ->
                invitationService.respondToInvitation(
                        carerPrincipal(ORG_A, carerId), versioned.getId(), InvitationDecision.ACCEPT, null, null));
        assertEquals(ConflictReasonCodes.INVITATION_NOT_PENDING, ex.getReasonCode());
        assertEquals(InvitationStatus.WITHDRAWN, versioned.getStatus());
        verifyNoInteractions(orchestrationClient);
        verify(kafkaTemplate).send(eq(InvitationService.INVITATION_EVENTS_TOPIC), eq(versioned.getId().toString()), any(InvitationWithdrawn.class));
    }
}
