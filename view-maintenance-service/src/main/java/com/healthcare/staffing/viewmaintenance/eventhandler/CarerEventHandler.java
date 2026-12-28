package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.util.DecimalValues;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class CarerEventHandler {
    
    private static final Logger log = LoggerFactory.getLogger(CarerEventHandler.class);
    
    private final ViewProjectionService viewProjectionService;
    private final EligibilityRulesEngine eligibilityRulesEngine;

    @Autowired
    public CarerEventHandler(ViewProjectionService viewProjectionService,
                            EligibilityRulesEngine eligibilityRulesEngine) {
        this.viewProjectionService = viewProjectionService;
        this.eligibilityRulesEngine = eligibilityRulesEngine;
    }

    @KafkaListener(topics = "carer-events", groupId = "${spring.kafka.consumer.group-id}")
    public void handleCarerEvent(ConsumerRecord<String, Object> record) {
        Header correlationHeader = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        String correlationId = CorrelationIds.normalizeOrGenerate(
                correlationHeader != null ? correlationHeader.value() : null);
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        try {
            Object event = record.value();
            String eventId = (event instanceof CarerEvent carerEvent) ? carerEvent.getEventId() : "unknown";
            log.info("Received carer event type={} eventId={}", event.getClass().getSimpleName(), eventId);

            if (event instanceof NewCarer) {
                handleNewCarer((NewCarer) event);
            } else if (event instanceof CarerUpdated) {
                handleCarerUpdated((CarerUpdated) event);
            } else {
                log.warn("Unhandled carer event type: {}", event.getClass().getSimpleName());
            }
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }

    private void handleNewCarer(NewCarer event) {
        log.info("Processing NewCarer event");
        
        // Create carer projection data
        EligibilityRulesEngine.CarerProjection carerProjection = 
            new EligibilityRulesEngine.CarerProjection(
                event.getCarerId(),
                event.getOrganisationId(),
                event.getFirstName(),
                event.getLastName(),
                event.getEmail(),
                event.getPhone(),
                event.getGrade(),
                event.getQualifications(),
                event.getLocation(),
                event.getVisaStatus(),
                event.getMaxTravelDistance()
            );
        
        // Store carer data
        viewProjectionService.storeCarerData(event.getCarerId(), carerProjection);
        log.info("Stored carer projection");
        
        // Find all eligible shifts for this new carer
        updateEligibilityProjectionsForNewCarer(event.getCarerId(), carerProjection);
        log.info("Updated eligibility projections for new carer");
    }

    private void handleCarerUpdated(CarerUpdated event) {
        log.info("Processing CarerUpdated event");
        
        // Get existing carer data
        EligibilityRulesEngine.CarerProjection existingCarer = 
            viewProjectionService.getCarerData(event.getCarerId());
        
        if (existingCarer == null) {
            log.warn("Carer not found for CarerUpdated event");
            return; // Carer not found, might be a race condition
        }
        
        // Update carer data with changes
        boolean significantChange = updateCarerProjectionWithChanges(existingCarer, event);
        
        // If there were significant changes that affect eligibility, recalculate projections
        if (significantChange) {
            viewProjectionService.storeCarerData(event.getCarerId(), existingCarer);
            updateEligibilityProjectionsForModifiedCarer(event.getCarerId(), existingCarer);
            log.info("Updated carer data and eligibility projections");
        } else {
            log.info("No significant eligibility changes for carer");
        }
    }

    private void updateEligibilityProjectionsForNewCarer(UUID carerId, 
                                                        EligibilityRulesEngine.CarerProjection carer) {
        List<EligibleShiftDto> eligibleShifts = new ArrayList<>();
        
        // Get all bookings and check eligibility
        Set<String> bookingIds = viewProjectionService.getAllBookingIds();
        
        for (String bookingIdStr : bookingIds) {
            UUID bookingId = UUID.fromString(bookingIdStr);
            EligibilityRulesEngine.BookingProjection booking = 
                viewProjectionService.getBookingData(bookingId);
            
            if (booking != null && eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking)) {
                // Add to eligible shifts list
                EligibleShiftDto eligibleShift = createEligibleShiftDto(booking, carer);
                eligibleShifts.add(eligibleShift);
                
                // Add this carer to the booking's eligible carers list
                addCarerToBookingEligibleCarers(bookingId, carer, booking);
            }
        }
        
        // Update the available shifts projection for this carer
        viewProjectionService.updateAvailableShiftsForCarer(carerId, eligibleShifts);
    }

    private void updateEligibilityProjectionsForModifiedCarer(UUID carerId,
                                                             EligibilityRulesEngine.CarerProjection carer) {
        // Preserve existing BOOKED shifts so suspension or profile edits do not hide assigned work
        List<EligibleShiftDto> currentShifts = viewProjectionService.getAvailableShiftsForCarer(carerId);
        List<EligibleShiftDto> preservedBookedShifts = currentShifts == null
                ? List.of()
                : currentShifts.stream()
                        .filter(shift -> "BOOKED".equals(shift.getStatus()))
                        .toList();
        Set<UUID> bookedShiftIds = preservedBookedShifts.stream()
                .map(EligibleShiftDto::getBookingId)
                .collect(java.util.stream.Collectors.toSet());

        // Remove carer from non-booked shift eligibility lists while keeping CarerData intact
        viewProjectionService.removeCarerFromUnbookedShiftProjections(carerId, bookedShiftIds);

        // Recalculate open eligible shifts and retain existing BOOKED assignments
        List<EligibleShiftDto> updatedShifts = new ArrayList<>(preservedBookedShifts);
        Set<String> bookingIds = viewProjectionService.getAllBookingIds();

        for (String bookingIdStr : bookingIds) {
            UUID bookingId = UUID.fromString(bookingIdStr);
            if (bookedShiftIds.contains(bookingId)) {
                continue;
            }
            EligibilityRulesEngine.BookingProjection booking =
                    viewProjectionService.getBookingData(bookingId);

            if (booking != null
                    && !hasTimeConflictWithBookedShifts(booking, preservedBookedShifts)
                    && eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking)) {
                updatedShifts.add(createEligibleShiftDto(booking, carer));
                addCarerToBookingEligibleCarers(bookingId, carer, booking);
            }
        }

        viewProjectionService.updateAvailableShiftsForCarer(carerId, updatedShifts);
    }

    private static boolean hasTimeConflictWithBookedShifts(
            EligibilityRulesEngine.BookingProjection candidate,
            List<EligibleShiftDto> bookedShifts) {
        if (candidate.getStartTime() == null || candidate.getEndTime() == null) {
            return false;
        }
        for (EligibleShiftDto booked : bookedShifts) {
            if (booked.getStartTime() != null && booked.getEndTime() != null
                    && candidate.getStartTime().isBefore(booked.getEndTime())
                    && booked.getStartTime().isBefore(candidate.getEndTime())) {
                return true;
            }
        }
        return false;
    }

    private boolean updateCarerProjectionWithChanges(EligibilityRulesEngine.CarerProjection carer,
                                                    CarerUpdated event) {
        boolean significantChange = false;
        
        for (var entry : event.getChangedFields().entrySet()) {
            String field = entry.getKey();
            @SuppressWarnings("unchecked")
            var changeMap = (Map<String, Object>) entry.getValue();
            Object newValue = changeMap.get("new");
            
            switch (field) {
                case "firstName":
                    carer.setFirstName((String) newValue);
                    // Personal info changes don't affect eligibility, but we store them for display
                    break;
                case "lastName":
                    carer.setLastName((String) newValue);
                    // Personal info changes don't affect eligibility, but we store them for display
                    break;
                case "email":
                    carer.setEmail((String) newValue);
                    // Personal info changes don't affect eligibility, but we store them for display
                    break;
                case "phone":
                    carer.setPhone((String) newValue);
                    // Personal info changes don't affect eligibility, but we store them for display
                    break;
                case "grade":
                    carer.setGrade((String) newValue);
                    significantChange = true;
                    break;
                case "location":
                    carer.setLocation((String) newValue);
                    significantChange = true;
                    break;
                case "qualifications":
                    @SuppressWarnings("unchecked")
                    List<String> newQualifications = (List<String>) newValue;
                    carer.setQualifications(newQualifications);
                    significantChange = true;
                    break;
                case "visaStatus":
                    carer.setVisaStatus((String) newValue);
                    significantChange = true;
                    break;
                case "maxTravelDistance":
                    carer.setMaxTravelDistance(DecimalValues.fromExactInteger(newValue, "maxTravelDistance"));
                    significantChange = true;
                    break;
                case "status":
                    if (newValue != null && !(newValue instanceof String)) {
                        throw new IllegalArgumentException("status must be a string");
                    }
                    carer.setStatus((String) newValue);
                    significantChange = true;
                    break;
                // All relevant fields are now handled
            }
        }
        
        return significantChange;
    }

    private void addCarerToBookingEligibleCarers(UUID bookingId, 
                                                EligibilityRulesEngine.CarerProjection carer,
                                                EligibilityRulesEngine.BookingProjection booking) {
        List<com.healthcare.staffing.shared.dto.EligibleCarerDto> existingEligibleCarers = 
            viewProjectionService.getEligibleCarersForShift(bookingId);
        List<com.healthcare.staffing.shared.dto.EligibleCarerDto> eligibleCarers =
            existingEligibleCarers == null ? new ArrayList<>() : new ArrayList<>(existingEligibleCarers);
        
        // Create new carer DTO
        com.healthcare.staffing.shared.dto.EligibleCarerDto carerDto = createEligibleCarerDto(carer, booking);
        
        // Add to list if not already present
        if (eligibleCarers.stream().noneMatch(c -> c.getCarerId().equals(carer.getCarerId()))) {
            eligibleCarers.add(carerDto);
            viewProjectionService.updateEligibleCarersForShift(bookingId, eligibleCarers);
        }
    }

    private EligibleShiftDto createEligibleShiftDto(EligibilityRulesEngine.BookingProjection booking,
                                                   EligibilityRulesEngine.CarerProjection carer) {
        // Calculate distance for this specific carer
        double distance = calculateDistance(carer.getLocation(), booking.getLocation());
        
        return new EligibleShiftDto(
            booking.getBookingId(),
            booking.getOrganisationId(),
            booking.getFacilityId(),
            null, // facilityName not available in projection (would need facility service lookup)
            booking.getShift(),
            booking.getStartTime(),
            booking.getEndTime(),
            booking.getGrade(),
            booking.getHourlyRate(),
            booking.getLocation(),
            booking.getSpecialRequirements(),
            booking.getRequiredQualifications(),
            "OPEN", // default status
            distance
        );
    }

    private com.healthcare.staffing.shared.dto.EligibleCarerDto createEligibleCarerDto(
            EligibilityRulesEngine.CarerProjection carer,
            EligibilityRulesEngine.BookingProjection booking) {
        // Calculate distance for display purposes
        double distance = calculateDistance(carer.getLocation(), booking.getLocation());
        
        return new com.healthcare.staffing.shared.dto.EligibleCarerDto(
            carer.getCarerId(),
            carer.getOrganisationId(),
            carer.getFirstName(),
            carer.getLastName(),
            carer.getEmail(),
            carer.getPhone(),
            carer.getLocation(),
            carer.getGrade(),
            carer.getQualifications(),
            carer.getVisaStatus(),
            carer.getMaxTravelDistance(),
            distance,
            true // available (since they passed eligibility check)
        );
    }

    private double calculateDistance(String location1, String location2) {
        // Simplified distance calculation - in production use actual geolocation
        if (location1.equals(location2)) {
            return 0.0;
        }
        return Math.random() * 50; // Random distance for demo
    }
}
