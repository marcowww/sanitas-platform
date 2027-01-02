package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.domain.ShiftRequest;
import com.healthcare.staffing.booking.domain.TimesheetStatus;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.dto.TimesheetEntry;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.booking.service.ShiftGate.LockedShift;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.ConflictReasonCodes;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import com.healthcare.staffing.shared.util.GeoCoordinates;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.criteria.Predicate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional
public class BookingService {

    private final BookingRepository bookingRepository;
    private final BookingIdempotencyRecordRepository idempotencyRecordRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final Clock clock;
    private final ShiftGate gate;

    /** Upper bound on one shift's recorded duration, to reject mistyped dates. */
    private static final Duration MAX_WORKED_DURATION = Duration.ofHours(24);
    static final String BOOKING_EVENTS_TOPIC = "booking-events";
    private static final String OPERATION_BOOK = "BOOK";
    private static final String OPERATION_PULLOUT = "PULLOUT";

    @Autowired
    public BookingService(BookingRepository bookingRepository,
                          BookingIdempotencyRecordRepository idempotencyRecordRepository,
                          KafkaTemplate<String, Object> kafkaTemplate,
                          Clock clock,
                          ShiftGate gate) {
        this.bookingRepository = bookingRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.clock = clock;
        this.gate = gate;
    }

    public Booking createBooking(
            SanitasPrincipal principal,
            UUID requestedOrganisationId,
            UUID facilityId,
            String shift,
            Instant startTime,
            Instant endTime,
            String grade,
            BigDecimal hourlyRate,
            String location,
            String specialRequirements,
            List<String> requiredQualifications) {
        return createBooking(
                principal, requestedOrganisationId, facilityId, shift, startTime, endTime,
                grade, hourlyRate, location, null, null, specialRequirements, requiredQualifications);
    }

    public Booking createBooking(
            SanitasPrincipal principal,
            UUID requestedOrganisationId,
            UUID facilityId,
            String shift,
            Instant startTime,
            Instant endTime,
            String grade,
            BigDecimal hourlyRate,
            String location,
            Double latitude,
            Double longitude,
            String specialRequirements,
            List<String> requiredQualifications) {
        Objects.requireNonNull(principal, "principal must not be null");
        UUID organisationId = principal.resolveOrganisationIdForWrite(requestedOrganisationId);
        principal.requireCanManageFacility(organisationId, facilityId);
        String actor = principal.auditActor();

        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new DomainValidationException("endTime must be after startTime");
        }
        GeoCoordinates.validateOptionalPair(latitude, longitude);
        BigDecimal normalizedRate = validateAndNormalizeHourlyRate(hourlyRate);

        List<String> mutableQualifications = requiredQualifications == null ? null : new ArrayList<>(requiredQualifications);
        Booking booking = new Booking(
                organisationId,
                facilityId,
                shift,
                startTime,
                endTime,
                grade,
                normalizedRate,
                location,
                specialRequirements,
                mutableQualifications,
                actor);
        booking.setLatitude(latitude);
        booking.setLongitude(longitude);

        Booking savedBooking = bookingRepository.saveAndFlush(booking);

        // Emit v1 BookingCreated event carrying tenancy, aggregate version, and authenticated actor
        BookingCreated event = new BookingCreated(
                savedBooking.getId(),
                organisationId,
                facilityId,
                shift,
                startTime,
                endTime,
                grade,
                normalizedRate,
                location,
                latitude,
                longitude,
                specialRequirements,
                requiredQualifications,
                versionOf(savedBooking),
                actor);

        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);

        return savedBooking;
    }

    public Booking updateBooking(
            SanitasPrincipal principal, UUID bookingId, BookingUpdates updates, String modificationReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        if (updates == null) {
            throw new DomainValidationException("updates must not be null");
        }
        LockedShift lockedShift = gate.lock(bookingId);
        Booking booking = lockedShift.booking();

        principal.requireCanManageFacility(booking.getOrganisationId(), booking.getFacilityId());
        String actor = principal.auditActor();

        if (!booking.canEdit()) {
            throw new DomainConflictException(
                    "Booking can only be updated while OPEN or HELD (current status: " + booking.getStatus() + ")");
        }

        Instant effectiveStartTime = updates.getStartTime() != null ? updates.getStartTime() : booking.getStartTime();
        Instant effectiveEndTime = updates.getEndTime() != null ? updates.getEndTime() : booking.getEndTime();
        if (updates.getStartTime() != null || updates.getEndTime() != null) {
            if (effectiveStartTime == null || effectiveEndTime == null || !effectiveEndTime.isAfter(effectiveStartTime)) {
                throw new DomainValidationException("endTime must be after startTime");
            }
        }

        BookingChanges changes = new BookingChanges();
        BigDecimal previousRate = booking.getHourlyRate();

        if (updates.getShift() != null && !updates.getShift().equals(booking.getShift())) {
            changes.setShift(updates.getShift());
            booking.setShift(updates.getShift());
        }

        if (updates.getStartTime() != null && !updates.getStartTime().equals(booking.getStartTime())) {
            changes.setStartTime(updates.getStartTime());
            booking.setStartTime(updates.getStartTime());
        }

        if (updates.getEndTime() != null && !updates.getEndTime().equals(booking.getEndTime())) {
            changes.setEndTime(updates.getEndTime());
            booking.setEndTime(updates.getEndTime());
        }

        if (updates.getHourlyRate() != null) {
            BigDecimal newRate = validateAndNormalizeHourlyRate(updates.getHourlyRate());
            if (booking.getHourlyRate() == null || newRate.compareTo(booking.getHourlyRate()) != 0) {
                changes.setHourlyRate(newRate);
                booking.setHourlyRate(newRate);
            }
        }

        if (updates.getSpecialRequirements() != null
                && !Objects.equals(updates.getSpecialRequirements(), booking.getSpecialRequirements())) {
            changes.setSpecialRequirements(updates.getSpecialRequirements());
            booking.setSpecialRequirements(updates.getSpecialRequirements());
        }

        // Require latitude and longitude together on updates; never mix a single new coordinate with a stale partner
        GeoCoordinates.validateOptionalPair(updates.getLatitude(), updates.getLongitude());

        boolean locationChanged = updates.getLocation() != null && !updates.getLocation().equals(booking.getLocation());
        boolean hasExistingCoordinates = booking.getLatitude() != null || booking.getLongitude() != null;
        if (locationChanged && hasExistingCoordinates && updates.getLatitude() == null) {
            throw new DomainValidationException(
                    "latitude and longitude must be provided when changing location on a booking with coordinates");
        }

        if (locationChanged) {
            changes.setLocation(updates.getLocation());
            booking.setLocation(updates.getLocation());
        }

        if (updates.getLatitude() != null) {
            if (!Objects.equals(updates.getLatitude(), booking.getLatitude())) {
                changes.setLatitude(updates.getLatitude());
                booking.setLatitude(updates.getLatitude());
            }
            if (!Objects.equals(updates.getLongitude(), booking.getLongitude())) {
                changes.setLongitude(updates.getLongitude());
                booking.setLongitude(updates.getLongitude());
            }
        }

        if (updates.getGrade() != null && !updates.getGrade().equals(booking.getGrade())) {
            changes.setGrade(updates.getGrade());
            booking.setGrade(updates.getGrade());
        }

        if (updates.getRequiredQualifications() != null
                && !Objects.equals(updates.getRequiredQualifications(), booking.getRequiredQualifications())) {
            List<String> newQualifications = List.copyOf(updates.getRequiredQualifications());
            changes.setRequiredQualifications(newQualifications);
            booking.setRequiredQualifications(new ArrayList<>(newQualifications));
        }

        if (!changes.isEmpty()) {
            booking.setUpdatedBy(actor);
            if (ShiftTermsPolicy.isMaterialChange(changes, previousRate)) {
                booking.termsChanged();
            }
            // Compared with the pay each carer asked for, like invitations: a smaller rise isn't a cut
            gate.end(lockedShift,
                    request -> ShiftTermsPolicy.isMaterialChange(changes, request.getHourlyRate()),
                    request -> request.close(ShiftRequest.CloseReason.TERMS_CHANGED,
                            booking.getTermsVersion(), actor, lockedShift.now()));
            Booking savedBooking = gate.save(lockedShift);

            // Emit v1 BookingModified event with typed changes, aggregate version, and authenticated actor
            BookingModified event = new BookingModified(
                    bookingId,
                    changes,
                    modificationReason != null ? modificationReason : "",
                    versionOf(savedBooking),
                    actor);
            kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);

            return savedBooking;
        }

        return booking;
    }

    public void cancelBooking(SanitasPrincipal principal, UUID bookingId, String cancellationReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        LockedShift lockedShift = gate.lock(bookingId);
        Booking booking = lockedShift.booking();

        principal.requireCanManageFacility(booking.getOrganisationId(), booking.getFacilityId());
        String actor = principal.auditActor();

        if (!booking.canCancel()) {
            throw new DomainConflictException(
                    "Booking cannot be cancelled from status " + booking.getStatus());
        }

        rejectIfTimesheetRecorded(booking);

        UUID previouslyAssignedCarerId = booking.getAssignedCarerId();
        booking.setAssignedCarerId(null);
        booking.setAssignmentToken(null);
        booking.setBookedBy(null);
        booking.setCancelledBy(actor);
        booking.setUpdatedBy(actor);
        gate.end(lockedShift, request -> true, request -> request.close(
                ShiftRequest.CloseReason.SHIFT_CANCELLED, booking.getTermsVersion(), actor, lockedShift.now()));
        booking.setStatus(Booking.BookingStatus.CANCELLED);
        Booking savedBooking = gate.save(lockedShift);

        // Emit v1 BookingCancelled event (preserving former carerId for reconciliation/unblocking)
        BookingCancelled event = new BookingCancelled(
                bookingId, cancellationReason, previouslyAssignedCarerId, versionOf(savedBooking), actor);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public void bookCarer(SanitasPrincipal principal, UUID bookingId, UUID carerId) {
        bookCarer(principal, bookingId, carerId, null);
    }

    public void bookCarer(SanitasPrincipal principal, UUID bookingId, UUID carerId, String rawIdempotencyKey) {
        Objects.requireNonNull(principal, "principal must not be null");
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String actor = principal.auditActor();

        // Fail fast before any DB lookup if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        LockedShift lockedShift = gate.lock(bookingId);
        Booking booking = lockedShift.booking();

        principal.requireCanOrchestrateBookingForCarer(booking.getOrganisationId(), booking.getFacilityId(), carerId);

        String fingerprint = OPERATION_BOOK + ":" + bookingId + ":" + carerId;
        if (idempotencyKey != null) {
            Optional<BookingIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (existing.get().matches(OPERATION_BOOK, bookingId, carerId, fingerprint)) {
                    return;
                }
                throw new DomainConflictException(
                        "Idempotency-Key was already used with different request parameters");
            }
        }

        if (!lockedShift.active().isEmpty() && !principal.isCarer()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.CARERS_WAITING,
                    "Carers are waiting for an answer on this shift");
        }
        if (!booking.canBook() || !lockedShift.active().isEmpty()) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.SHIFT_NOT_OPEN,
                    "Booking is not available for assignment");
        }

        // A late release of this carer's earlier hold could otherwise remove the time block of this booking
        if (gate.isTimeNotReleased(lockedShift, carerId)) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.TRY_AGAIN_SHORTLY,
                    "This carer's earlier request for this shift is still finishing; try again shortly");
        }

        booking.setAssignedCarerId(carerId);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignmentToken(idempotencyKey);
        booking.setBookedBy(actor);
        booking.setUpdatedBy(actor);
        Booking savedBooking = gate.save(lockedShift);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new BookingIdempotencyRecord(idempotencyKey, OPERATION_BOOK, bookingId, carerId, fingerprint));
        }

        // Emit v1 BookingBooked event with unspoofable authenticated actor
        BookingBooked event = new BookingBooked(bookingId, carerId, versionOf(savedBooking), actor);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public void pulloutCarer(SanitasPrincipal principal, UUID bookingId, UUID carerId, String pulloutReason) {
        pulloutCarer(principal, bookingId, carerId, pulloutReason, null, null);
    }

    public void pulloutCarer(
            SanitasPrincipal principal,
            UUID bookingId,
            UUID carerId,
            String pulloutReason,
            String rawIdempotencyKey,
            String rawExpectedAssignmentToken) {
        Objects.requireNonNull(principal, "principal must not be null");
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String expectedToken = IdempotencyKeys.normalizeOptionalAssignmentToken(rawExpectedAssignmentToken);
        String actor = principal.auditActor();

        // Fail fast before any DB lookup if a CARER targets another carer's ID
        principal.requireCanInitiateCarerOperation(carerId);

        LockedShift lockedShift = gate.lock(bookingId);
        Booking booking = lockedShift.booking();

        principal.requireCanOrchestrateBookingForCarer(booking.getOrganisationId(), booking.getFacilityId(), carerId);

        String fingerprint = OPERATION_PULLOUT + ":" + bookingId + ":" + carerId + ":"
                + (expectedToken != null ? expectedToken : "");
        if (idempotencyKey != null) {
            Optional<BookingIdempotencyRecord> existing = idempotencyRecordRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                if (existing.get().matches(OPERATION_PULLOUT, bookingId, carerId, fingerprint)) {
                    return;
                }
                throw new DomainConflictException(
                        "Idempotency-Key was already used with different request parameters");
            }
        }

        if (!booking.canPullout()) {
            throw new DomainConflictException(
                    "Carer can only be pulled out from a BOOKED booking (current status: " + booking.getStatus() + ")");
        }

        rejectIfTimesheetRecorded(booking);

        if (!carerId.equals(booking.getAssignedCarerId())) {
            throw new DomainConflictException("Carer is not assigned to this booking");
        }

        if (expectedToken != null && !expectedToken.equals(booking.getAssignmentToken())) {
            throw new DomainConflictException("Booking assignment token does not match current assignment");
        }

        booking.setAssignedCarerId(null);
        booking.setAssignmentToken(null);
        booking.setBookedBy(null);
        booking.setUpdatedBy(actor);
        booking.setStatus(Booking.BookingStatus.OPEN);
        Booking savedBooking = gate.save(lockedShift);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new BookingIdempotencyRecord(idempotencyKey, OPERATION_PULLOUT, bookingId, carerId, fingerprint));
        }

        // Emit v1 BookingPullout event with unspoofable authenticated actor
        BookingPullout event = new BookingPullout(bookingId, carerId, pulloutReason, versionOf(savedBooking), actor);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public Booking submitWorkedHours(SanitasPrincipal principal, UUID bookingId, TimesheetEntry entry) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(entry, "entry must not be null");
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        boolean manager = principal.isOrgAdmin() || principal.isFacilityManager();
        authorizeWorkedHours(principal, booking);
        String actor = principal.auditActor();

        if (booking.getStatus() != Booking.BookingStatus.BOOKED) {
            throw new DomainConflictException(
                    "Worked hours can only be submitted for a BOOKED booking (current status: "
                            + booking.getStatus() + ")");
        }
        // A manager must not silently replace someone else's figures: that goes through completion,
        // which requires an adjustment reason.
        if (manager && booking.getTimesheetStatus() == TimesheetStatus.SUBMITTED
                && !actor.equals(booking.getTimesheetSubmittedBy())) {
            throw new DomainConflictException(
                    "Worked hours were already submitted; adjust them when completing the booking");
        }
        Instant now = clock.instant();
        requireShiftStarted(booking, now);

        ValidatedTimesheet timesheet = validateTimesheet(entry, now);
        booking.submitTimesheet(timesheet.start(), timesheet.end(), timesheet.breakMinutes(),
                timesheet.workedHours(), blankToNull(entry.notes()), actor, now.truncatedTo(ChronoUnit.MICROS));
        booking.setUpdatedBy(actor);
        // No event: nothing downstream depends on unconfirmed hours.
        return bookingRepository.saveAndFlush(booking);
    }

    public Booking completeBooking(
            SanitasPrincipal principal, UUID bookingId, TimesheetEntry entry, String adjustmentReason) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(entry, "entry must not be null");
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        principal.requireCanManageFacility(booking.getOrganisationId(), booking.getFacilityId());
        String actor = principal.auditActor();

        if (!booking.canComplete()) {
            throw new DomainConflictException(
                    "Only BOOKED bookings can be marked COMPLETED (current status: " + booking.getStatus() + ")");
        }
        Instant now = clock.instant();
        requireShiftStarted(booking, now);

        boolean submitted = booking.getTimesheetStatus() == TimesheetStatus.SUBMITTED;
        String notes = blankToNull(entry.notes());
        TimesheetEntry effective = submitted
                ? new TimesheetEntry(
                        entry.actualStartTime() != null ? entry.actualStartTime() : booking.getActualStartTime(),
                        entry.actualEndTime() != null ? entry.actualEndTime() : booking.getActualEndTime(),
                        entry.breakMinutes() != null ? entry.breakMinutes() : booking.getBreakMinutes(),
                        notes != null ? notes : booking.getTimesheetNotes())
                : new TimesheetEntry(entry.actualStartTime(), entry.actualEndTime(), entry.breakMinutes(), notes);
        ValidatedTimesheet timesheet = validateTimesheet(effective, now);

        String reason = blankToNull(adjustmentReason);
        if (submitted && reason == null && changesSubmission(booking, timesheet, effective.notes())) {
            throw new DomainValidationException("adjustmentReason is required when changing submitted worked hours");
        }

        booking.confirmTimesheet(timesheet.start(), timesheet.end(), timesheet.breakMinutes(),
                timesheet.workedHours(), effective.notes(), reason, actor, now.truncatedTo(ChronoUnit.MICROS));
        booking.setStatus(Booking.BookingStatus.COMPLETED);
        booking.setCompletedBy(actor);
        booking.setUpdatedBy(actor);
        Booking savedBooking = bookingRepository.saveAndFlush(booking);

        // Emit v1 BookingCompleted event so read projections remove the completed shift
        BookingCompleted event = new BookingCompleted(
                savedBooking.getId(), savedBooking.getAssignedCarerId(), versionOf(savedBooking), actor);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);

        return savedBooking;
    }

    private static void authorizeWorkedHours(SanitasPrincipal principal, Booking booking) {
        if (principal.isOrgAdmin() || principal.isFacilityManager()) {
            principal.requireCanManageFacility(booking.getOrganisationId(), booking.getFacilityId());
            return;
        }
        if (principal.isCarer()
                && principal.requireOrgId().equals(booking.getOrganisationId())
                && principal.requireCarerId().equals(booking.getAssignedCarerId())) {
            return;
        }
        throw new DomainForbiddenException("Caller is not authorised to submit worked hours for this booking");
    }

    private static void requireShiftStarted(Booking booking, Instant now) {
        if (now.isBefore(booking.getStartTime())) {
            throw new DomainConflictException("Worked hours cannot be recorded before the shift has started");
        }
    }

    private static void rejectIfTimesheetRecorded(Booking booking) {
        if (booking.getTimesheetStatus() != TimesheetStatus.NONE) {
            throw DomainConflictException.withReasonCode(
                    ConflictReasonCodes.TIMESHEET_ALREADY_SUBMITTED,
                    "Worked hours have already been submitted for this booking");
        }
    }

    private static ValidatedTimesheet validateTimesheet(TimesheetEntry entry, Instant now) {
        if (entry.actualStartTime() == null || entry.actualEndTime() == null || entry.breakMinutes() == null) {
            throw new DomainValidationException("actualStartTime, actualEndTime and breakMinutes are required");
        }
        // Match database precision so a later comparison with the stored values is exact
        Instant start = entry.actualStartTime().truncatedTo(ChronoUnit.MICROS);
        Instant end = entry.actualEndTime().truncatedTo(ChronoUnit.MICROS);
        if (!end.isAfter(start)) {
            throw new DomainValidationException("actualEndTime must be after actualStartTime");
        }
        if (end.isAfter(now)) {
            throw new DomainValidationException("actualEndTime must not be in the future");
        }
        Duration duration = Duration.between(start, end);
        if (duration.compareTo(MAX_WORKED_DURATION) > 0) {
            throw new DomainValidationException("Worked time must not exceed 24 hours");
        }
        Duration breakDuration = Duration.ofMinutes(entry.breakMinutes());
        if (breakDuration.isNegative() || breakDuration.compareTo(duration) >= 0) {
            throw new DomainValidationException("breakMinutes must be at least 0 and shorter than the worked time");
        }
        BigDecimal workedHours = BigDecimal.valueOf(duration.minus(breakDuration).toSeconds())
                .divide(BigDecimal.valueOf(3600), 2, RoundingMode.HALF_UP);
        return new ValidatedTimesheet(start, end, entry.breakMinutes(), workedHours);
    }

    private static boolean changesSubmission(Booking booking, ValidatedTimesheet timesheet, String notes) {
        return !timesheet.start().equals(booking.getActualStartTime())
                || !timesheet.end().equals(booking.getActualEndTime())
                || timesheet.breakMinutes() != booking.getBreakMinutes()
                || (booking.getTimesheetNotes() != null && !booking.getTimesheetNotes().equals(notes));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private record ValidatedTimesheet(Instant start, Instant end, int breakMinutes, BigDecimal workedHours) {
    }

    @Transactional(readOnly = true)
    public Booking getBooking(SanitasPrincipal principal, UUID bookingId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));
        authorizeBookingRead(principal, booking);
        return booking;
    }

    @Transactional(readOnly = true)
    public PageResponse<BookingResponse> getBookings(
            SanitasPrincipal principal,
            Booking.BookingStatus status,
            boolean assignedToMe,
            UUID assignedCarerId,
            int page,
            int size) {
        Objects.requireNonNull(principal, "principal must not be null");
        PageResponse.validatePagination(page, size);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.ASC, "id")));

        Specification<Booking> visible = visibleTo(principal);
        UUID ownCarerId = null;
        if (assignedToMe) {
            ownCarerId = principal.carerId();
            if (ownCarerId == null) {
                throw new DomainValidationException("assignedToMe requires a caller with a carer_id claim");
            }
        }
        if (assignedCarerId != null && !principal.isOrgAdmin() && !principal.isFacilityManager()) {
            throw new DomainForbiddenException("Only administrators and facility managers can filter by assignedCarerId");
        }

        Page<Booking> result = bookingRepository.findAll(
                visible.and(matching(status, ownCarerId, assignedCarerId)), pageable);

        List<BookingResponse> items = result.getContent().stream()
                .map(booking -> BookingResponse.from(booking, principal))
                .toList();
        return new PageResponse<>(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast());
    }

    /** The bookings a caller may list, before any optional filter narrows them. */
    private Specification<Booking> visibleTo(SanitasPrincipal principal) {
        if (principal.isOrgAdmin()) {
            UUID orgId = principal.requireOrgId();
            return (root, query, cb) -> cb.equal(root.get("organisationId"), orgId);
        }
        if (principal.isFacilityManager()) {
            UUID orgId = principal.requireOrgId();
            Set<UUID> facilityIds = principal.requireFacilityIds();
            return (root, query, cb) -> cb.and(
                    cb.equal(root.get("organisationId"), orgId),
                    root.get("facilityId").in(facilityIds));
        }
        if (principal.isCarer()) {
            UUID orgId = principal.requireOrgId();
            UUID carerId = principal.requireCarerId();
            return (root, query, cb) -> cb.and(
                    cb.equal(root.get("organisationId"), orgId),
                    cb.or(
                            cb.and(
                                    cb.equal(root.get("status"), Booking.BookingStatus.OPEN),
                                    cb.isTrue(root.get("openToCarers"))),
                            cb.equal(root.get("assignedCarerId"), carerId),
                            cb.and(
                                    root.get("status").in(Booking.BookingStatus.OPEN, Booking.BookingStatus.HELD),
                                    cb.or(
                                            gate.ownRequest(root, query, cb, carerId),
                                            gate.ownInvitation(root, query, cb, carerId)))));
        }
        throw new DomainForbiddenException("Insufficient permissions to list bookings");
    }

    private static Specification<Booking> matching(
            Booking.BookingStatus status, UUID ownCarerId, UUID assignedCarerId) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (ownCarerId != null) {
                predicates.add(cb.equal(root.get("assignedCarerId"), ownCarerId));
            }
            if (assignedCarerId != null) {
                predicates.add(cb.equal(root.get("assignedCarerId"), assignedCarerId));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private void authorizeBookingRead(SanitasPrincipal principal, Booking booking) {
        if (principal.isSystemReconciler()) {
            return;
        }
        UUID callerOrgId = principal.requireOrgId();
        if (booking.getOrganisationId() == null || !callerOrgId.equals(booking.getOrganisationId())) {
            throw new DomainForbiddenException("Caller is not authorised for this booking's organisation");
        }
        if (principal.isOrgAdmin()) {
            return;
        }
        if (principal.isFacilityManager()) {
            Set<UUID> allowedFacilities = principal.requireFacilityIds();
            if (booking.getFacilityId() == null || !allowedFacilities.contains(booking.getFacilityId())) {
                throw new DomainForbiddenException("Caller is not authorised for this booking's facility");
            }
            return;
        }
        if (principal.isCarer()) {
            UUID callerCarerId = principal.requireCarerId();
            boolean visibleToCarer =
                    (booking.getStatus() == Booking.BookingStatus.OPEN && booking.isOpenToCarers())
                    || callerCarerId.equals(booking.getAssignedCarerId())
                    || (booking.isOpenOrHeld() && gate.isRequestedOrInvited(booking.getId(), callerCarerId));
            if (!visibleToCarer) {
                throw new DomainForbiddenException("Carer is not authorised to view another carer's booking");
            }
            return;
        }
        throw new DomainForbiddenException("Insufficient permissions to view booking");
    }

    static BigDecimal validateAndNormalizeHourlyRate(BigDecimal hourlyRate) {
        if (hourlyRate == null) {
            throw new InvalidHourlyRateException("hourlyRate must be provided");
        }
        BigDecimal normalized;
        try {
            normalized = hourlyRate.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new InvalidHourlyRateException(
                    "hourlyRate must be a finite number with at most two decimal places", e);
        }
        if (normalized.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidHourlyRateException("hourlyRate must be positive");
        }
        if (normalized.precision() > 38) {
            throw new InvalidHourlyRateException("hourlyRate exceeds database precision");
        }
        return normalized;
    }

    private static long versionOf(Booking booking) {
        return booking.getVersion() != null ? booking.getVersion() : 0L;
    }
}
