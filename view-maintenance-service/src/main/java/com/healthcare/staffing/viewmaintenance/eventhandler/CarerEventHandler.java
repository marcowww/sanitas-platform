package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.*;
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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class CarerEventHandler {

    private static final Logger log = LoggerFactory.getLogger(CarerEventHandler.class);

    private final ViewProjectionService viewProjectionService;
    private final EligibilityRulesEngine eligibilityRulesEngine;
    private final ProjectionMutationLock projectionMutationLock;

    public CarerEventHandler(ViewProjectionService viewProjectionService,
                            EligibilityRulesEngine eligibilityRulesEngine) {
        this(viewProjectionService, eligibilityRulesEngine, new ProjectionMutationLock());
    }

    @Autowired
    public CarerEventHandler(ViewProjectionService viewProjectionService,
                            EligibilityRulesEngine eligibilityRulesEngine,
                            ProjectionMutationLock projectionMutationLock) {
        this.viewProjectionService = viewProjectionService;
        this.eligibilityRulesEngine = eligibilityRulesEngine;
        this.projectionMutationLock = projectionMutationLock;
    }

    @KafkaListener(topics = "carer-events", groupId = "${spring.kafka.consumer.group-id}")
    public void handleCarerEvent(ConsumerRecord<String, Object> record) {
        Header correlationHeader = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        String correlationId = CorrelationIds.normalizeOrGenerate(
                correlationHeader != null ? correlationHeader.value() : null);
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        try {
            Object event = record.value();
            if (event instanceof CarerEvent carerEvent) {
                log.info("Received carer event type={} eventId={} schemaVersion={} aggregateVersion={}",
                        event.getClass().getSimpleName(),
                        carerEvent.getEventId(),
                        carerEvent.getSchemaVersion(),
                        carerEvent.getAggregateVersion());
                if (carerEvent.getSchemaVersion() != CarerEvent.CURRENT_SCHEMA_VERSION) {
                    throw new IllegalArgumentException(
                            "Unsupported carer event schemaVersion: " + carerEvent.getSchemaVersion());
                }
            } else {
                log.warn("Unhandled carer event type: {}", event != null ? event.getClass().getSimpleName() : "null");
                return;
            }

            projectionMutationLock.runLocked(() -> {
                if (event instanceof NewCarer newCarer) {
                    handleNewCarer(newCarer);
                } else if (event instanceof CarerUpdated carerUpdated) {
                    handleCarerUpdated(carerUpdated);
                } else if (event instanceof CarerDeleted carerDeleted) {
                    handleCarerDeleted(carerDeleted);
                } else {
                    log.warn("Unhandled carer event type: {}", event.getClass().getSimpleName());
                }
            });
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }

    private void handleNewCarer(NewCarer event) {
        log.info("Processing NewCarer event");

        EligibilityRulesEngine.CarerProjection carerProjection =
                new EligibilityRulesEngine.CarerProjection(
                        event.getCarerId(),
                        event.getOrganisationId(),
                        event.getFirstName(),
                        event.getLastName(),
                        event.getGrade(),
                        event.getQualifications(),
                        event.getLocation(),
                        event.getLatitude(),
                        event.getLongitude(),
                        event.getWorkAuthorization(),
                        event.getMaxTravelDistance(),
                        event.getStatus()
                );

        viewProjectionService.storeCarerData(event.getCarerId(), carerProjection);
        log.info("Stored carer projection");

        reconcileEligibilityForCarer(event.getCarerId(), carerProjection);
        log.info("Updated eligibility projections for new carer");
    }

    private void handleCarerUpdated(CarerUpdated event) {
        log.info("Processing CarerUpdated event");

        EligibilityRulesEngine.CarerProjection existingCarer =
                viewProjectionService.getCarerData(event.getCarerId());

        if (existingCarer == null) {
            log.warn("Carer not found for CarerUpdated event");
            return;
        }

        CarerChanges changes = event.getChanges();
        if (changes == null || changes.isEmpty()) {
            log.info("No projected changes in CarerUpdated event");
            return;
        }

        boolean significantChange = applyCarerChanges(existingCarer, changes);
        // Always persist source projection changes even for display-only edits (RM-02 / #2)
        viewProjectionService.storeCarerData(event.getCarerId(), existingCarer);

        if (significantChange) {
            reconcileEligibilityForCarer(event.getCarerId(), existingCarer);
            log.info("Updated carer data and eligibility projections");
        } else {
            refreshDisplayFieldsInShiftProjections(event.getCarerId(), existingCarer);
            log.info("Updated carer display projection without eligibility recalculation");
        }
    }

    private void handleCarerDeleted(CarerDeleted event) {
        log.info("Processing CarerDeleted erasure event");
        viewProjectionService.removeCarerProjections(event.getCarerId());
        log.info("Purged all Redis projections for erased carer");
    }

    /**
     * Reconciles per-entry Hash eligibility for a carer using atomic HSET/HDEL operations:
     * - Preserves existing BOOKED shifts unchanged
     * - Evaluates ONLY OPEN bookings (never re-opens BOOKED bookings; RM-06 / #44)
     * - Never bulk-deletes the carer's hash so concurrent BookingCreated HSETs are never lost (RM-04 / #18)
     */
    private void reconcileEligibilityForCarer(UUID carerId, EligibilityRulesEngine.CarerProjection carer) {
        List<EligibleShiftDto> currentShifts = viewProjectionService.getAvailableShiftsForCarer(carerId);
        List<EligibleShiftDto> preservedBookedShifts = currentShifts == null
                ? List.of()
                : currentShifts.stream()
                        .filter(shift -> "BOOKED".equals(shift.getStatus()))
                        .toList();
        Set<UUID> bookedShiftIds = preservedBookedShifts.stream()
                .map(EligibleShiftDto::getBookingId)
                .collect(java.util.stream.Collectors.toSet());

        Set<UUID> previousOpenShiftIds = new HashSet<>();
        if (currentShifts != null) {
            for (EligibleShiftDto shift : currentShifts) {
                if (shift.getBookingId() != null && !"BOOKED".equals(shift.getStatus())) {
                    previousOpenShiftIds.add(shift.getBookingId());
                }
            }
        }

        EligibilityRulesEngine.CarerScheduleSummary schedule = new EligibilityRulesEngine.CarerScheduleSummary(
                preservedBookedShifts.stream()
                        .filter(s -> s.getStartTime() != null && s.getEndTime() != null)
                        .map(s -> new EligibilityRulesEngine.ScheduledInterval(
                                s.getBookingId(), s.getStartTime(), s.getEndTime()))
                        .toList());

        Set<UUID> nowEligibleForShiftIds = new HashSet<>();
        Set<UUID> nowOpenToCarerShiftIds = new HashSet<>();
        Set<String> allBookingIds = viewProjectionService.getAllBookingIds();

        for (String bookingIdStr : allBookingIds) {
            UUID bookingId = UUID.fromString(bookingIdStr);
            if (bookedShiftIds.contains(bookingId)) {
                continue;
            }
            EligibilityRulesEngine.BookingProjection booking =
                    viewProjectionService.getBookingData(bookingId);

            if (booking != null && booking.isOpen()) {
                EligibilityRulesEngine.EligibilityEvaluation evaluation =
                        eligibilityRulesEngine.evaluate(carer, schedule, booking);
                if (evaluation.isDefaultFeedMatch()) {
                    nowEligibleForShiftIds.add(bookingId);
                    viewProjectionService.putEligibleCarerForShift(
                            bookingId, createEligibleCarerDto(carer, evaluation.distanceMiles()));
                    if (booking.isOpenToCarers()) {
                        nowOpenToCarerShiftIds.add(bookingId);
                        viewProjectionService.putAvailableShiftForCarer(
                                carerId, createEligibleShiftDto(booking, evaluation.distanceMiles()));
                    } else if (previousOpenShiftIds.contains(bookingId)) {
                        viewProjectionService.removeAvailableShiftForCarer(carerId, bookingId);
                    }
                    continue;
                }
            }
            viewProjectionService.removeEligibleCarerFromShift(bookingId, carerId);
            if (previousOpenShiftIds.contains(bookingId)) {
                viewProjectionService.removeAvailableShiftForCarer(carerId, bookingId);
            }
        }

        // Clean up any previously projected OPEN shifts that are no longer indexed or no longer open to carers
        for (UUID staleShiftId : previousOpenShiftIds) {
            if (!nowOpenToCarerShiftIds.contains(staleShiftId)) {
                viewProjectionService.removeAvailableShiftForCarer(carerId, staleShiftId);
            }
            if (!nowEligibleForShiftIds.contains(staleShiftId)) {
                viewProjectionService.removeEligibleCarerFromShift(staleShiftId, carerId);
            }
        }
    }

    private void refreshDisplayFieldsInShiftProjections(UUID carerId,
                                                        EligibilityRulesEngine.CarerProjection carer) {
        for (String bookingIdStr : viewProjectionService.getAllBookingIds()) {
            UUID bookingId = UUID.fromString(bookingIdStr);
            EligibleCarerDto existing = viewProjectionService.getEligibleCarerForShift(bookingId, carerId);
            if (existing != null) {
                existing.setFirstName(carer.getFirstName());
                existing.setLastName(carer.getLastName());
                viewProjectionService.putEligibleCarerForShift(bookingId, existing);
            }
        }
    }

    private boolean applyCarerChanges(EligibilityRulesEngine.CarerProjection carer, CarerChanges changes) {
        boolean significantChange = false;

        if (changes.getFirstName() != null) {
            carer.setFirstName(changes.getFirstName());
        }
        if (changes.getLastName() != null) {
            carer.setLastName(changes.getLastName());
        }
        if (changes.getLocation() != null) {
            carer.setLocation(changes.getLocation());
            significantChange = true;
        }
        if (changes.getLatitude() != null) {
            carer.setLatitude(changes.getLatitude());
            significantChange = true;
        }
        if (changes.getLongitude() != null) {
            carer.setLongitude(changes.getLongitude());
            significantChange = true;
        }
        if (changes.getGrade() != null) {
            carer.setGrade(changes.getGrade());
            significantChange = true;
        }
        if (changes.getQualifications() != null) {
            carer.setQualifications(new ArrayList<>(changes.getQualifications()));
            significantChange = true;
        }
        if (changes.getWorkAuthorization() != null) {
            carer.setWorkAuthorization(changes.getWorkAuthorization());
            significantChange = true;
        }
        if (changes.getMaxTravelDistance() != null) {
            carer.setMaxTravelDistance(changes.getMaxTravelDistance());
            significantChange = true;
        }
        if (changes.getStatus() != null) {
            carer.setStatus(changes.getStatus());
            significantChange = true;
        }

        return significantChange;
    }

    private EligibleShiftDto createEligibleShiftDto(EligibilityRulesEngine.BookingProjection booking,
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
                "OPEN",
                distanceMiles
        );
    }

    private EligibleCarerDto createEligibleCarerDto(
            EligibilityRulesEngine.CarerProjection carer,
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
}
