package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ProjectionMutationLock;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class BookingEventHandler {

    private static final Logger log = LoggerFactory.getLogger(BookingEventHandler.class);

    private final ViewProjectionService viewProjectionService;
    private final EligibilityRulesEngine eligibilityRulesEngine;
    private final ProjectionMutationLock projectionMutationLock;

    public BookingEventHandler(ViewProjectionService viewProjectionService,
                              EligibilityRulesEngine eligibilityRulesEngine) {
        this(viewProjectionService, eligibilityRulesEngine, new ProjectionMutationLock());
    }

    @Autowired
    public BookingEventHandler(ViewProjectionService viewProjectionService,
                              EligibilityRulesEngine eligibilityRulesEngine,
                              ProjectionMutationLock projectionMutationLock) {
        this.viewProjectionService = viewProjectionService;
        this.eligibilityRulesEngine = eligibilityRulesEngine;
        this.projectionMutationLock = projectionMutationLock;
    }

    @KafkaListener(topics = "booking-events", groupId = "${spring.kafka.consumer.group-id}")
    public void handleBookingEvent(ConsumerRecord<String, Object> record) {
        Header correlationHeader = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        String correlationId = CorrelationIds.normalizeOrGenerate(
                correlationHeader != null ? correlationHeader.value() : null);
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        try {
            Object event = record.value();
            if (event instanceof BookingEvent bookingEvent) {
                log.info("Received booking event type={} eventId={} schemaVersion={} aggregateVersion={}",
                        event.getClass().getSimpleName(),
                        bookingEvent.getEventId(),
                        bookingEvent.getSchemaVersion(),
                        bookingEvent.getAggregateVersion());
                if (bookingEvent.getSchemaVersion() != BookingEvent.CURRENT_SCHEMA_VERSION) {
                    throw new IllegalArgumentException(
                            "Unsupported booking event schemaVersion: " + bookingEvent.getSchemaVersion());
                }
            } else {
                log.warn("Unhandled booking event type: {}", event != null ? event.getClass().getSimpleName() : "null");
                return;
            }

            projectionMutationLock.runLocked(() -> {
                if (event instanceof BookingCreated bookingCreated) {
                    handleBookingCreated(bookingCreated);
                } else if (event instanceof BookingModified bookingModified) {
                    handleBookingModified(bookingModified);
                } else if (event instanceof BookingCancelled bookingCancelled) {
                    handleBookingCancelled(bookingCancelled);
                } else if (event instanceof BookingBooked bookingBooked) {
                    handleBookingBooked(bookingBooked);
                } else if (event instanceof BookingPullout bookingPullout) {
                    handleBookingPullout(bookingPullout);
                } else if (event instanceof BookingCompleted bookingCompleted) {
                    handleBookingCompleted(bookingCompleted);
                } else if (event instanceof BookingOpenToCarersChanged openToCarersChanged) {
                    handleBookingOpenToCarersChanged(openToCarersChanged);
                } else {
                    log.warn("Unhandled booking event type: {}", event.getClass().getSimpleName());
                }
            });
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }

    private void handleBookingCreated(BookingCreated event) {
        log.info("Processing BookingCreated event");

        EligibilityRulesEngine.BookingProjection bookingProjection =
                new EligibilityRulesEngine.BookingProjection(
                        event.getBookingId(),
                        event.getOrganisationId(),
                        event.getFacilityId(),
                        event.getShift(),
                        event.getGrade(),
                        event.getHourlyRate(),
                        event.getRequiredQualifications(),
                        event.getLocation(),
                        event.getLatitude(),
                        event.getLongitude(),
                        event.getSpecialRequirements(),
                        event.getStartTime(),
                        event.getEndTime()
                );
        bookingProjection.setStatus("OPEN");
        bookingProjection.setAssignedCarerId(null);

        viewProjectionService.storeBookingData(event.getBookingId(), bookingProjection);
        log.info("Stored booking projection");

        reconcileEligibilityForOpenBooking(event.getBookingId(), bookingProjection);
        log.info("Updated eligibility projections for new booking");
    }

    private void handleBookingModified(BookingModified event) {
        EligibilityRulesEngine.BookingProjection existingBooking =
                viewProjectionService.getBookingData(event.getBookingId());

        if (existingBooking == null) {
            return;
        }

        BookingChanges changes = event.getChanges();
        if (changes == null || changes.isEmpty()) {
            return;
        }

        boolean significantChange = applyBookingChanges(existingBooking, changes);
        // Always persist source projection changes even for display-only edits (RM-02 / #2)
        viewProjectionService.storeBookingData(event.getBookingId(), existingBooking);

        // Never re-open or re-broadcast eligibility for a BOOKED shift (RM-06 / #44)
        if (!existingBooking.isOpen()) {
            if (existingBooking.getAssignedCarerId() != null) {
                refreshShiftDetailsForCarer(existingBooking.getAssignedCarerId(), existingBooking);
            }
            return;
        }

        if (significantChange) {
            reconcileEligibilityForOpenBooking(event.getBookingId(), existingBooking);
        } else {
            refreshDisplayFieldsInCarerProjections(event.getBookingId(), existingBooking);
        }
    }

    private void handleBookingCancelled(BookingCancelled event) {
        UUID bookingId = event.getBookingId();
        EligibilityRulesEngine.BookingProjection cancelledBooking =
                viewProjectionService.getBookingData(bookingId);
        UUID previouslyAssignedCarerId = event.getPreviouslyAssignedCarerId() != null
                ? event.getPreviouslyAssignedCarerId()
                : (cancelledBooking != null ? cancelledBooking.getAssignedCarerId() : null);

        viewProjectionService.removeBookingProjections(bookingId);

        // When cancelling a BOOKED shift, restore the freed carer's eligibility for overlapping OPEN shifts
        if (cancelledBooking != null && previouslyAssignedCarerId != null) {
            restoreCarerEligibilityAfterFreedWindow(previouslyAssignedCarerId, cancelledBooking);
        }
    }

    private void handleBookingCompleted(BookingCompleted event) {
        viewProjectionService.removeBookingProjections(event.getBookingId());
    }

    private void handleBookingOpenToCarersChanged(BookingOpenToCarersChanged event) {
        UUID bookingId = event.getBookingId();
        EligibilityRulesEngine.BookingProjection existingBooking =
                viewProjectionService.getBookingData(bookingId);
        if (existingBooking == null) {
            return;
        }

        long eventVersion = event.getAggregateVersion();
        if (eventVersion < existingBooking.getOpenToCarersVersion()) {
            log.debug("Ignoring stale BookingOpenToCarersChanged aggregateVersion={} < {}",
                    eventVersion, existingBooking.getOpenToCarersVersion());
            return;
        }

        existingBooking.setOpenToCarers(event.isOpenToCarers());
        existingBooking.setOpenToCarersVersion(eventVersion);
        viewProjectionService.storeBookingData(bookingId, existingBooking);

        // Store the latest mark even while BOOKED (so a later pullout sees it),
        // but only mutate carers' open-shift lists when the shift is currently OPEN.
        if (!existingBooking.isOpen()) {
            return;
        }

        if (event.isOpenToCarers()) {
            reconcileEligibilityForOpenBooking(bookingId, existingBooking);
        } else {
            hideOpenBookingFromCarers(bookingId);
        }
    }

    private void hideOpenBookingFromCarers(UUID bookingId) {
        Set<UUID> affectedCarers = new HashSet<>(viewProjectionService.getEligibleCarerIdsForShift(bookingId));
        for (String carerIdStr : viewProjectionService.getAllCarerIds()) {
            affectedCarers.add(UUID.fromString(carerIdStr));
        }
        for (UUID carerId : affectedCarers) {
            EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(carerId, bookingId);
            if (existingShift != null && !"BOOKED".equals(existingShift.getStatus())) {
                viewProjectionService.removeAvailableShiftForCarer(carerId, bookingId);
            }
        }
    }

    private void handleBookingBooked(BookingBooked event) {
        log.info("Processing BookingBooked event");

        UUID bookingId = event.getBookingId();
        UUID assignedCarerId = event.getCarerId();

        EligibilityRulesEngine.BookingProjection bookedBooking =
                viewProjectionService.getBookingData(bookingId);

        if (bookedBooking == null) {
            log.warn("Booking data not found for booked booking; event processing aborted");
            return;
        }

        // Defense-in-depth tenancy guard: ignore BookingBooked if carer and booking organisations differ
        EligibilityRulesEngine.CarerProjection assignedCarer = viewProjectionService.getCarerData(assignedCarerId);
        if (assignedCarer != null
                && (bookedBooking.getOrganisationId() == null
                        || !bookedBooking.getOrganisationId().equals(assignedCarer.getOrganisationId()))) {
            log.warn("Ignoring BookingBooked event due to organisation mismatch between booking and carer");
            return;
        }

        // Persist BOOKED status + assignedCarerId in BookingData so rebuilds never re-open this shift (RM-06 / #44)
        bookedBooking.setStatus("BOOKED");
        bookedBooking.setAssignedCarerId(assignedCarerId);
        viewProjectionService.storeBookingData(bookingId, bookedBooking);

        // 1. Remove this booking from all other carers' shift hashes and clear open candidate list
        Set<UUID> previouslyEligibleCarers = viewProjectionService.getEligibleCarerIdsForShift(bookingId);
        for (UUID otherCarerId : previouslyEligibleCarers) {
            if (!otherCarerId.equals(assignedCarerId)) {
                viewProjectionService.removeAvailableShiftForCarer(otherCarerId, bookingId);
            }
        }
        viewProjectionService.clearEligibleCarersForShift(bookingId);

        // 2. Record the shift as BOOKED in the assigned carer's shift hash (atomic HSET)
        if (!viewProjectionService.isCarerDeleted(assignedCarerId)) {
            EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(assignedCarerId, bookingId);
            Double distanceMiles = existingShift != null && existingShift.getDistanceMiles() != null
                    ? existingShift.getDistanceMiles()
                    : eligibilityRulesEngine.calculateDistanceMiles(assignedCarer, bookedBooking);
            EligibleShiftDto bookedShiftDto = existingShift != null
                    ? updateShiftDtoFromProjection(existingShift, bookedBooking, "BOOKED", distanceMiles)
                    : createEligibleShiftDto(bookedBooking, "BOOKED", distanceMiles);
            viewProjectionService.putAvailableShiftForCarer(assignedCarerId, bookedShiftDto);
        }

        // 3. Remove the assigned carer from all OTHER OPEN bookings that overlap in time
        int conflictsResolved = removeCarerFromConflictingBookings(assignedCarerId, bookedBooking);

        log.info("Booking projection processing completed; removed carers: {}, resolved conflicts: {}",
                Math.max(0, previouslyEligibleCarers.size() - 1), conflictsResolved);
    }

    private void handleBookingPullout(BookingPullout event) {
        UUID bookingId = event.getBookingId();
        UUID pulledOutCarerId = event.getCarerId();

        EligibilityRulesEngine.BookingProjection bookingProjection =
                viewProjectionService.getBookingData(bookingId);

        if (bookingProjection == null) {
            return;
        }

        // 1. Mark booking OPEN again in BookingData and clear assignedCarerId (RM-06 / #44)
        bookingProjection.setStatus("OPEN");
        bookingProjection.setAssignedCarerId(null);
        viewProjectionService.storeBookingData(bookingId, bookingProjection);

        // Remove the old BOOKED entry for the pulled-out carer before re-evaluating eligibility
        viewProjectionService.removeAvailableShiftForCarer(pulledOutCarerId, bookingId);

        // 2. Reconcile eligible carers for the reopened booking
        reconcileEligibilityForOpenBooking(bookingId, bookingProjection);

        // 3. Restore the carer's eligibility for other OPEN bookings that previously overlapped (RM-07 / #5)
        restoreCarerEligibilityAfterFreedWindow(pulledOutCarerId, bookingProjection);

        log.info("Processed carer pullout and restored eligibility");
    }

    /**
     * Reconciles per-entry Hash eligibility for an OPEN booking using atomic HSET/HDEL operations
     * without deleting BookingData or performing whole-list read-modify-writes (RM-04 / #18).
     */
    private void reconcileEligibilityForOpenBooking(UUID bookingId,
                                                    EligibilityRulesEngine.BookingProjection booking) {
        if (!booking.isOpen()) {
            return;
        }

        Set<UUID> previouslyEligible = new HashSet<>(viewProjectionService.getEligibleCarerIdsForShift(bookingId));
        Set<UUID> nowEligible = new HashSet<>();

        for (String carerIdStr : viewProjectionService.getAllCarerIds()) {
            UUID carerId = UUID.fromString(carerIdStr);
            if (viewProjectionService.isCarerDeleted(carerId)) {
                continue;
            }
            EligibilityRulesEngine.CarerProjection carer = viewProjectionService.getCarerData(carerId);
            if (carer == null) {
                continue;
            }

            EligibilityRulesEngine.EligibilityEvaluation evaluation = eligibilityRulesEngine.evaluate(
                    carer, buildCarerScheduleSummary(carerId), booking);
            if (evaluation.isDefaultFeedMatch()) {
                nowEligible.add(carerId);
                viewProjectionService.putEligibleCarerForShift(
                        bookingId, createEligibleCarerDto(carer, evaluation.distanceMiles()));
                if (booking.isOpenToCarers()) {
                    viewProjectionService.putAvailableShiftForCarer(
                            carerId, createEligibleShiftDto(booking, "OPEN", evaluation.distanceMiles()));
                } else {
                    EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(carerId, bookingId);
                    if (existingShift != null && !"BOOKED".equals(existingShift.getStatus())) {
                        viewProjectionService.removeAvailableShiftForCarer(carerId, bookingId);
                    }
                }
            }
        }

        // Remove carers who are no longer eligible (never remove a BOOKED entry)
        for (UUID oldCarerId : previouslyEligible) {
            if (!nowEligible.contains(oldCarerId)) {
                viewProjectionService.removeEligibleCarerFromShift(bookingId, oldCarerId);
                EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(oldCarerId, bookingId);
                if (existingShift == null || !"BOOKED".equals(existingShift.getStatus())) {
                    viewProjectionService.removeAvailableShiftForCarer(oldCarerId, bookingId);
                }
            }
        }
    }

    private void refreshDisplayFieldsInCarerProjections(UUID bookingId,
                                                        EligibilityRulesEngine.BookingProjection booking) {
        Set<UUID> affectedCarers = new HashSet<>(viewProjectionService.getEligibleCarerIdsForShift(bookingId));
        if (booking.getAssignedCarerId() != null) {
            affectedCarers.add(booking.getAssignedCarerId());
        }
        for (UUID carerId : affectedCarers) {
            refreshShiftDetailsForCarer(carerId, booking);
        }
    }

    private void refreshShiftDetailsForCarer(UUID carerId, EligibilityRulesEngine.BookingProjection booking) {
        EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(carerId, booking.getBookingId());
        if (existingShift != null) {
            String preservedStatus = existingShift.getStatus() != null ? existingShift.getStatus() : booking.getStatus();
            viewProjectionService.putAvailableShiftForCarer(
                    carerId,
                    updateShiftDtoFromProjection(existingShift, booking, preservedStatus, existingShift.getDistanceMiles()));
        }
    }

    private boolean applyBookingChanges(EligibilityRulesEngine.BookingProjection booking,
                                        BookingChanges changes) {
        boolean significantChange = false;

        if (changes.getShift() != null) {
            booking.setShift(changes.getShift());
        }
        if (changes.getGrade() != null) {
            booking.setGrade(changes.getGrade());
            significantChange = true;
        }
        if (changes.getHourlyRate() != null) {
            booking.setHourlyRate(changes.getHourlyRate());
        }
        if (changes.getLocation() != null) {
            booking.setLocation(changes.getLocation());
            significantChange = true;
        }
        if (changes.getLatitude() != null) {
            booking.setLatitude(changes.getLatitude());
            significantChange = true;
        }
        if (changes.getLongitude() != null) {
            booking.setLongitude(changes.getLongitude());
            significantChange = true;
        }
        if (changes.getSpecialRequirements() != null) {
            booking.setSpecialRequirements(changes.getSpecialRequirements());
        }
        if (changes.getRequiredQualifications() != null) {
            booking.setRequiredQualifications(new ArrayList<>(changes.getRequiredQualifications()));
            significantChange = true;
        }
        if (changes.getStartTime() != null) {
            booking.setStartTime(changes.getStartTime());
            significantChange = true;
        }
        if (changes.getEndTime() != null) {
            booking.setEndTime(changes.getEndTime());
            significantChange = true;
        }

        return significantChange;
    }

    private EligibilityRulesEngine.CarerScheduleSummary buildCarerScheduleSummary(UUID carerId) {
        List<EligibleShiftDto> carerShifts = viewProjectionService.getAvailableShiftsForCarer(carerId);
        if (carerShifts == null || carerShifts.isEmpty()) {
            return EligibilityRulesEngine.CarerScheduleSummary.empty();
        }
        List<EligibilityRulesEngine.ScheduledInterval> bookedIntervals = new ArrayList<>();
        for (EligibleShiftDto shift : carerShifts) {
            if ("BOOKED".equals(shift.getStatus())
                    && shift.getStartTime() != null
                    && shift.getEndTime() != null) {
                bookedIntervals.add(new EligibilityRulesEngine.ScheduledInterval(
                        shift.getBookingId(), shift.getStartTime(), shift.getEndTime()));
            }
        }
        return new EligibilityRulesEngine.CarerScheduleSummary(bookedIntervals);
    }

    private int removeCarerFromConflictingBookings(UUID carerId, EligibilityRulesEngine.BookingProjection bookedBooking) {
        int conflictsResolved = 0;

        for (String bookingIdStr : viewProjectionService.getAllBookingIds()) {
            UUID otherBookingId = UUID.fromString(bookingIdStr);
            if (otherBookingId.equals(bookedBooking.getBookingId())) {
                continue;
            }

            EligibilityRulesEngine.BookingProjection otherBooking =
                    viewProjectionService.getBookingData(otherBookingId);

            if (otherBooking == null || !otherBooking.isOpen()) {
                continue;
            }

            if (hasTimeOverlap(bookedBooking, otherBooking)) {
                viewProjectionService.removeEligibleCarerFromShift(otherBookingId, carerId);
                EligibleShiftDto existingShift = viewProjectionService.getAvailableShiftForCarer(carerId, otherBookingId);
                if (existingShift != null && !"BOOKED".equals(existingShift.getStatus())) {
                    viewProjectionService.removeAvailableShiftForCarer(carerId, otherBookingId);
                }
                conflictsResolved++;
            }
        }

        return conflictsResolved;
    }

    /**
     * Restores a carer's eligibility for OPEN bookings that previously overlapped with a pulled-out
     * or cancelled BOOKED shift. Uses authoritative projected booking status ({@code BookingData.isOpen()})
     * rather than inspecting whether {@code EligibleCarersPerShift} happens to be non-empty, so OPEN
     * bookings with zero eligible carers are properly restored while BOOKED or cancelled/completed
     * bookings are never restored (RM-07 / #5).
     */
    private void restoreCarerEligibilityAfterFreedWindow(UUID carerId, EligibilityRulesEngine.BookingProjection freedBooking) {
        if (viewProjectionService.isCarerDeleted(carerId)) {
            return;
        }
        EligibilityRulesEngine.CarerProjection carer = viewProjectionService.getCarerData(carerId);
        if (carer == null) {
            log.warn("Carer data not found for freed-window eligibility restoration");
            return;
        }

        EligibilityRulesEngine.CarerScheduleSummary schedule = buildCarerScheduleSummary(carerId);

        for (String bookingIdStr : viewProjectionService.getAllBookingIds()) {
            UUID otherBookingId = UUID.fromString(bookingIdStr);
            if (otherBookingId.equals(freedBooking.getBookingId())) {
                continue;
            }

            EligibilityRulesEngine.BookingProjection otherBooking =
                    viewProjectionService.getBookingData(otherBookingId);

            if (otherBooking == null || !otherBooking.isOpen()) {
                continue;
            }

            if (hasTimeOverlap(freedBooking, otherBooking)) {
                EligibilityRulesEngine.EligibilityEvaluation evaluation =
                        eligibilityRulesEngine.evaluate(carer, schedule, otherBooking);
                if (evaluation.isDefaultFeedMatch()) {
                    viewProjectionService.putEligibleCarerForShift(
                            otherBookingId, createEligibleCarerDto(carer, evaluation.distanceMiles()));
                    if (otherBooking.isOpenToCarers()) {
                        viewProjectionService.putAvailableShiftForCarer(
                                carerId, createEligibleShiftDto(otherBooking, "OPEN", evaluation.distanceMiles()));
                    }
                    log.info("Restored carer eligibility for a previously conflicting OPEN booking");
                }
            }
        }
    }

    private boolean hasTimeOverlap(EligibilityRulesEngine.BookingProjection booking1,
                                   EligibilityRulesEngine.BookingProjection booking2) {
        if (booking1.getStartTime() == null || booking1.getEndTime() == null
                || booking2.getStartTime() == null || booking2.getEndTime() == null) {
            return false;
        }
        return hasTimeOverlap(
                booking1.getStartTime(), booking1.getEndTime(),
                booking2.getStartTime(), booking2.getEndTime());
    }

    private boolean hasTimeOverlap(Instant start1, Instant end1,
                                   Instant start2, Instant end2) {
        // Half-open [start, end) overlap: back-to-back shifts (end1 == start2) do not conflict
        return start1.isBefore(end2) && start2.isBefore(end1);
    }

    private EligibleCarerDto createEligibleCarerDto(EligibilityRulesEngine.CarerProjection carer,
                                                    Double distanceMiles) {
        return new EligibleCarerDto(
                carer.getCarerId(),
                carer.getOrganisationId(),
                carer.getFirstName(),
                carer.getLastName(),
                carer.getLocation(),
                carer.getGrade(),
                carer.getQualifications(),
                carer.getMaxTravelDistance(),
                distanceMiles,
                true
        );
    }

    private EligibleShiftDto createEligibleShiftDto(
            EligibilityRulesEngine.BookingProjection booking,
            String status,
            Double distanceMiles) {
        return new EligibleShiftDto(
                booking.getBookingId(),
                booking.getOrganisationId(),
                booking.getFacilityId(),
                null,
                booking.getShift(),
                booking.getStartTime(),
                booking.getEndTime(),
                booking.getGrade(),
                booking.getHourlyRate(),
                booking.getLocation(),
                booking.getSpecialRequirements(),
                booking.getRequiredQualifications(),
                status,
                distanceMiles
        );
    }

    private EligibleShiftDto updateShiftDtoFromProjection(
            EligibleShiftDto existing,
            EligibilityRulesEngine.BookingProjection booking,
            String status,
            Double distanceMiles) {
        existing.setOrganisationId(booking.getOrganisationId());
        existing.setFacilityId(booking.getFacilityId());
        existing.setShift(booking.getShift());
        existing.setStartTime(booking.getStartTime());
        existing.setEndTime(booking.getEndTime());
        existing.setGrade(booking.getGrade());
        existing.setHourlyRate(booking.getHourlyRate());
        existing.setLocation(booking.getLocation());
        existing.setSpecialRequirements(booking.getSpecialRequirements());
        existing.setRequiredQualifications(booking.getRequiredQualifications());
        existing.setStatus(status);
        existing.setDistanceMiles(distanceMiles);
        return existing;
    }
}
