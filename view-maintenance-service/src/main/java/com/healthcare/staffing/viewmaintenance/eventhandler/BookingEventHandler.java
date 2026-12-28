package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.*;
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
import java.util.Set;
import java.util.UUID;

@Component
public class BookingEventHandler {
    
    private static final Logger log = LoggerFactory.getLogger(BookingEventHandler.class);
    
    private final ViewProjectionService viewProjectionService;
    private final EligibilityRulesEngine eligibilityRulesEngine;

    @Autowired
    public BookingEventHandler(ViewProjectionService viewProjectionService,
                              EligibilityRulesEngine eligibilityRulesEngine) {
        this.viewProjectionService = viewProjectionService;
        this.eligibilityRulesEngine = eligibilityRulesEngine;
    }

    @KafkaListener(topics = "booking-events", groupId = "${spring.kafka.consumer.group-id}")
    public void handleBookingEvent(ConsumerRecord<String, Object> record) {
        Header correlationHeader = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        String correlationId = CorrelationIds.normalizeOrGenerate(
                correlationHeader != null ? correlationHeader.value() : null);
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        try {
            Object event = record.value();
            String eventId = (event instanceof BookingEvent bookingEvent) ? bookingEvent.getEventId() : "unknown";
            log.info("Received booking event type={} eventId={}", event.getClass().getSimpleName(), eventId);

            if (event instanceof BookingCreated) {
                handleBookingCreated((BookingCreated) event);
            } else if (event instanceof BookingModified) {
                handleBookingModified((BookingModified) event);
            } else if (event instanceof BookingCancelled) {
                handleBookingCancelled((BookingCancelled) event);
            } else if (event instanceof BookingBooked) {
                handleBookingBooked((BookingBooked) event);
            } else if (event instanceof BookingPullout) {
                handleBookingPullout((BookingPullout) event);
            } else if (event instanceof BookingCompleted) {
                handleBookingCompleted((BookingCompleted) event);
            } else {
                log.warn("Unhandled booking event type: {}", event.getClass().getSimpleName());
            }
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }

    private void handleBookingCreated(BookingCreated event) {
        log.info("Processing BookingCreated event");
        
        // Create booking projection data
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
                event.getSpecialRequirements(),
                event.getStartTime(),
                event.getEndTime()
            );
        
        // Store booking data
        viewProjectionService.storeBookingData(event.getBookingId(), bookingProjection);
        log.info("Stored booking projection");
        
        // Find all eligible carers for this new booking
        updateEligibilityProjectionsForNewBooking(event.getBookingId(), bookingProjection);
        log.info("Updated eligibility projections for new booking");
    }

    private void handleBookingModified(BookingModified event) {
        // Get existing booking data
        EligibilityRulesEngine.BookingProjection existingBooking = 
            viewProjectionService.getBookingData(event.getBookingId());
        
        if (existingBooking == null) {
            return; // Booking not found, might be a race condition
        }
        
        // Update booking data with changes
        boolean significantChange = updateBookingProjectionWithChanges(existingBooking, event);
        
        if (significantChange) {
            updateEligibilityProjectionsForModifiedBooking(event.getBookingId(), existingBooking);
        } else if (event.getChangedFields().containsKey("hourlyRate")) {
            viewProjectionService.storeBookingData(event.getBookingId(), existingBooking);
            updateHourlyRateInCarerProjections(event.getBookingId(), existingBooking.getHourlyRate());
        }
    }

    private void handleBookingCancelled(BookingCancelled event) {
        // Remove all projections related to this booking
        viewProjectionService.removeBookingProjections(event.getBookingId());
    }

    private void handleBookingCompleted(BookingCompleted event) {
        // Remove completed booking from active projections so it neither stays BOOKED nor resurfaces as OPEN
        viewProjectionService.removeBookingProjections(event.getBookingId());
    }

    private void handleBookingBooked(BookingBooked event) {
        log.info("Processing BookingBooked event");
        
        // Get the booking details to check time overlap
        EligibilityRulesEngine.BookingProjection bookedBooking = 
            viewProjectionService.getBookingData(event.getBookingId());
        
        if (bookedBooking == null) {
            log.warn("Booking data not found for booked booking; event processing aborted");
            return;
        }

        // Defense-in-depth tenancy guard: ignore BookingBooked if carer and booking organisations differ
        EligibilityRulesEngine.CarerProjection assignedCarer = viewProjectionService.getCarerData(event.getCarerId());
        if (assignedCarer != null
                && (bookedBooking.getOrganisationId() == null
                        || !bookedBooking.getOrganisationId().equals(assignedCarer.getOrganisationId()))) {
            log.warn("Ignoring BookingBooked event due to organisation mismatch between booking and carer");
            return;
        }
        
        // Count eligible carers before processing
        List<EligibleCarerDto> originalEligibleCarers = 
            viewProjectionService.getEligibleCarersForShift(event.getBookingId());
        int originalEligibleCount = originalEligibleCarers.size();
        
        // Count carer's available shifts before processing
        List<EligibleShiftDto> carerOriginalShifts = 
            viewProjectionService.getAvailableShiftsForCarer(event.getCarerId());
        int carerOriginalShiftCount = carerOriginalShifts.size();
        
        log.info("Processing booking projection with {} eligible carers and {} available shifts",
                originalEligibleCount, carerOriginalShiftCount);
        
        // 1. Remove this booking from all carer availability lists except the assigned carer
        log.info("Removing booking from other carer availability projections");
        removeBookingFromCarerProjectionsExcept(event.getBookingId(), event.getCarerId());
        
        // 2. Update the booking status to show it's no longer available
        log.info("Updating booking projection status");
        updateBookingStatusInProjections(event.getBookingId(), "BOOKED");
        
        // 3. CRITICAL: Remove the assigned carer from all OTHER bookings that overlap in time
        log.info("Resolving availability conflicts");
        int conflictingBookingsRemoved = removeCarerFromConflictingBookings(event.getCarerId(), bookedBooking);
        
        // Post-processing metrics
        List<EligibleCarerDto> remainingEligibleCarers = 
            viewProjectionService.getEligibleCarersForShift(event.getBookingId());
        List<EligibleShiftDto> carerRemainingShifts = 
            viewProjectionService.getAvailableShiftsForCarer(event.getCarerId());
        
        int carersRemoved = originalEligibleCount - remainingEligibleCarers.size();
        int shiftsRemovedFromCarer = carerOriginalShiftCount - carerRemainingShifts.size();
        
        log.info("Booking projection processing completed; removed carers: {}, resolved conflicts: {}, remaining shifts: {}",
                carersRemoved, conflictingBookingsRemoved, carerRemainingShifts.size());
    }

    private void handleBookingPullout(BookingPullout event) {
        // When a carer pulls out, the booking becomes available again
        // AND the carer becomes available for other bookings that were previously conflicting
        
        EligibilityRulesEngine.BookingProjection bookingProjection = 
            viewProjectionService.getBookingData(event.getBookingId());
        
        if (bookingProjection != null) {
            // 1. Make the booking available again for all eligible carers
            updateEligibilityProjectionsForNewBooking(event.getBookingId(), bookingProjection);
            updateBookingStatusInProjections(event.getBookingId(), "OPEN");
            
            // 2. CRITICAL: Restore the carer's eligibility for other bookings that were previously conflicting
            restoreCarerEligibilityAfterPullout(event.getCarerId(), bookingProjection);
            
            log.info("Processed carer pullout and restored eligibility");
        }
    }

    private void updateEligibilityProjectionsForNewBooking(UUID bookingId, 
                                                          EligibilityRulesEngine.BookingProjection booking) {
        List<EligibleCarerDto> eligibleCarers = new ArrayList<>();
        
        // Get all carers and check eligibility
        Set<String> carerIds = viewProjectionService.getAllCarerIds();
        
        for (String carerIdStr : carerIds) {
            UUID carerId = UUID.fromString(carerIdStr);
            EligibilityRulesEngine.CarerProjection carer = viewProjectionService.getCarerData(carerId);
            
            if (carer != null
                    && !hasBookedShiftConflict(carerId, booking)
                    && eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking)) {
                // Add to eligible carers list
                EligibleCarerDto eligibleCarer = createEligibleCarerDto(carer, booking);
                eligibleCarers.add(eligibleCarer);
                
                // Add this booking to the carer's available shifts
                addBookingToCarerAvailableShifts(carerId, booking);
            }
        }
        
        // Update the eligible carers projection for this booking
        viewProjectionService.updateEligibleCarersForShift(bookingId, eligibleCarers);
    }

    private void updateEligibilityProjectionsForModifiedBooking(UUID bookingId,
                                                               EligibilityRulesEngine.BookingProjection booking) {
        // Remove this booking from all carer projections first
        viewProjectionService.removeBookingProjections(bookingId);
        viewProjectionService.storeBookingData(bookingId, booking);

        // Then recalculate eligibility as if it's a new booking
        updateEligibilityProjectionsForNewBooking(bookingId, booking);
    }

    private void updateHourlyRateInCarerProjections(UUID bookingId, java.math.BigDecimal hourlyRate) {
        for (EligibleCarerDto carer : viewProjectionService.getEligibleCarersForShift(bookingId)) {
            List<EligibleShiftDto> shifts = viewProjectionService.getAvailableShiftsForCarer(carer.getCarerId());
            boolean changed = false;
            for (EligibleShiftDto shift : shifts) {
                if (bookingId.equals(shift.getBookingId())) {
                    shift.setHourlyRate(hourlyRate);
                    changed = true;
                }
            }
            if (changed) {
                viewProjectionService.updateAvailableShiftsForCarer(carer.getCarerId(), shifts);
            }
        }
    }

    private boolean updateBookingProjectionWithChanges(EligibilityRulesEngine.BookingProjection booking,
                                                      BookingModified event) {
        boolean significantChange = false;
        
        for (var entry : event.getChangedFields().entrySet()) {
            String field = entry.getKey();
            @SuppressWarnings("unchecked")
            var changeMap = (java.util.Map<String, Object>) entry.getValue();
            Object newValue = changeMap.get("new");
            
            switch (field) {
                case "shift":
                    booking.setShift((String) newValue);
                    // Shift name changes don't affect eligibility, but we store them for display
                    break;
                case "grade":
                    booking.setGrade((String) newValue);
                    significantChange = true;
                    break;
                case "hourlyRate":
                    booking.setHourlyRate(DecimalValues.fromNumber(newValue, "hourlyRate"));
                    // Hourly rate changes don't affect eligibility, but we store them for display
                    break;
                case "location":
                    booking.setLocation((String) newValue);
                    significantChange = true;
                    break;
                case "specialRequirements":
                    booking.setSpecialRequirements((String) newValue);
                    // Special requirements changes don't affect basic eligibility, but we store them for display
                    break;
                case "requiredQualifications":
                    @SuppressWarnings("unchecked")
                    List<String> newQualifications = (List<String>) newValue;
                    booking.setRequiredQualifications(newQualifications);
                    significantChange = true;
                    break;
                case "startTime":
                    booking.setStartTime(parseLocalDateTime(newValue, "startTime"));
                    significantChange = true;
                    break;
                case "endTime":
                    booking.setEndTime(parseLocalDateTime(newValue, "endTime"));
                    significantChange = true;
                    break;
                // All relevant fields are now handled
            }
        }
        
        return significantChange;
    }

    private void removeBookingFromCarerProjectionsExcept(UUID bookingId, UUID exceptCarerId) {
        // Optimized approach: Get only the carers who were eligible for this shift
        // instead of iterating through ALL carers in the system
        List<EligibleCarerDto> eligibleCarers = viewProjectionService.getEligibleCarersForShift(bookingId);
        
        for (EligibleCarerDto eligibleCarer : eligibleCarers) {
            UUID carerId = eligibleCarer.getCarerId();
            
            // Skip the carer who got the booking
            if (!carerId.equals(exceptCarerId)) {
                List<EligibleShiftDto> availableShifts = 
                    viewProjectionService.getAvailableShiftsForCarer(carerId);
                
                availableShifts.removeIf(shift -> shift.getBookingId().equals(bookingId));
                viewProjectionService.updateAvailableShiftsForCarer(carerId, availableShifts);
            }
        }
        
        log.debug("Removed booking from eligible-carer projections; affected carers: {}",
                eligibleCarers.size() - 1);
    }

    private void updateBookingStatusInProjections(UUID bookingId, String status) {
        // Optimized approach: Get only the carers who were eligible for this booking
        // instead of iterating through ALL carers in the system
        List<EligibleCarerDto> eligibleCarers = viewProjectionService.getEligibleCarersForShift(bookingId);
        
        for (EligibleCarerDto eligibleCarer : eligibleCarers) {
            UUID carerId = eligibleCarer.getCarerId();
            List<EligibleShiftDto> availableShifts = 
                viewProjectionService.getAvailableShiftsForCarer(carerId);
            
            for (EligibleShiftDto shift : availableShifts) {
                if (shift.getBookingId().equals(bookingId)) {
                    shift.setStatus(status);
                }
            }
            
            viewProjectionService.updateAvailableShiftsForCarer(carerId, availableShifts);
        }
        
        log.debug("Updated booking projection status for {} eligible carers", eligibleCarers.size());
    }

    private void addBookingToCarerAvailableShifts(UUID carerId, 
                                                 EligibilityRulesEngine.BookingProjection booking) {
        List<EligibleShiftDto> existingShifts = 
            viewProjectionService.getAvailableShiftsForCarer(carerId);
        List<EligibleShiftDto> availableShifts =
            existingShifts == null ? new ArrayList<>() : new ArrayList<>(existingShifts);
        
        // Create new shift DTO
        EligibleShiftDto shiftDto = createEligibleShiftDto(booking);
        
        // Add to list if not already present
        if (availableShifts.stream().noneMatch(s -> s.getBookingId().equals(booking.getBookingId()))) {
            availableShifts.add(shiftDto);
            viewProjectionService.updateAvailableShiftsForCarer(carerId, availableShifts);
        }
    }

    private boolean hasBookedShiftConflict(UUID carerId, EligibilityRulesEngine.BookingProjection candidateBooking) {
        if (candidateBooking.getStartTime() == null || candidateBooking.getEndTime() == null) {
            return false;
        }
        List<EligibleShiftDto> carerShifts = viewProjectionService.getAvailableShiftsForCarer(carerId);
        if (carerShifts == null) {
            return false;
        }
        for (EligibleShiftDto shift : carerShifts) {
            if ("BOOKED".equals(shift.getStatus())
                    && !candidateBooking.getBookingId().equals(shift.getBookingId())
                    && shift.getStartTime() != null
                    && shift.getEndTime() != null
                    && hasTimeOverlap(
                            candidateBooking.getStartTime(), candidateBooking.getEndTime(),
                            shift.getStartTime(), shift.getEndTime())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes a carer from all bookings that have time conflicts with the newly assigned booking
     */
    private int removeCarerFromConflictingBookings(UUID carerId, EligibilityRulesEngine.BookingProjection bookedBooking) {
        // Optimized approach: Get only the shifts this carer was eligible for
        // instead of checking ALL bookings in the system
        List<EligibleShiftDto> carerAvailableShifts = 
            viewProjectionService.getAvailableShiftsForCarer(carerId);
        
        int conflictsResolved = 0;
        
        for (EligibleShiftDto availableShift : carerAvailableShifts) {
            UUID bookingId = availableShift.getBookingId();
            
            // Skip the booking that was just assigned
            if (bookingId.equals(bookedBooking.getBookingId())) {
                continue;
            }
            
            // Get booking details to check for time overlap
            EligibilityRulesEngine.BookingProjection otherBooking = 
                viewProjectionService.getBookingData(bookingId);
            
            if (otherBooking != null && hasTimeOverlap(bookedBooking, otherBooking)) {
                // Remove this carer from the conflicting booking's eligible carers list
                removeCarerFromBookingEligibility(carerId, bookingId);
                
                // Remove the conflicting booking from this carer's available shifts
                removeBookingFromCarerAvailableShifts(carerId, bookingId);
                
                conflictsResolved++;
                log.info("Removed carer from a conflicting booking");
            }
        }
        
        log.debug("Checked {} available shifts; resolved conflicts: {}",
                carerAvailableShifts.size(), conflictsResolved);
        
        return conflictsResolved;
    }

    /**
     * Checks if two bookings have overlapping time periods
     */
    private boolean hasTimeOverlap(EligibilityRulesEngine.BookingProjection booking1, 
                                  EligibilityRulesEngine.BookingProjection booking2) {
        return hasTimeOverlap(
                booking1.getStartTime(), booking1.getEndTime(),
                booking2.getStartTime(), booking2.getEndTime());
    }

    private boolean hasTimeOverlap(java.time.LocalDateTime start1, java.time.LocalDateTime end1,
                                   java.time.LocalDateTime start2, java.time.LocalDateTime end2) {
        // Half-open [start, end) overlap: back-to-back shifts (end1 == start2) do not conflict
        return start1.isBefore(end2) && start2.isBefore(end1);
    }

    /**
     * Removes a specific carer from a booking's eligible carers list
     */
    private void removeCarerFromBookingEligibility(UUID carerId, UUID bookingId) {
        List<EligibleCarerDto> eligibleCarers = 
            viewProjectionService.getEligibleCarersForShift(bookingId);
        
        eligibleCarers.removeIf(carer -> carer.getCarerId().equals(carerId));
        viewProjectionService.updateEligibleCarersForShift(bookingId, eligibleCarers);
    }

    /**
     * Removes a specific booking from a carer's available shifts list
     */
    private void removeBookingFromCarerAvailableShifts(UUID carerId, UUID bookingId) {
        List<EligibleShiftDto> availableShifts = 
            viewProjectionService.getAvailableShiftsForCarer(carerId);
        
        availableShifts.removeIf(shift -> shift.getBookingId().equals(bookingId));
        viewProjectionService.updateAvailableShiftsForCarer(carerId, availableShifts);
    }

    /**
     * Restores a carer's eligibility for bookings that no longer conflict after a pullout
     */
    private void restoreCarerEligibilityAfterPullout(UUID carerId, EligibilityRulesEngine.BookingProjection pulledOutBooking) {
        // Get carer data
        EligibilityRulesEngine.CarerProjection carer = viewProjectionService.getCarerData(carerId);
        if (carer == null) {
            log.warn("Carer data not found for pullout restoration");
            return;
        }
        
        // Check all other bookings to see if the carer is now eligible
        Set<String> allBookingIds = viewProjectionService.getAllBookingIds();
        
        for (String bookingIdStr : allBookingIds) {
            UUID bookingId = UUID.fromString(bookingIdStr);
            
            // Skip the booking they just pulled out from
            if (bookingId.equals(pulledOutBooking.getBookingId())) {
                continue;
            }
            
            EligibilityRulesEngine.BookingProjection otherBooking = 
                viewProjectionService.getBookingData(bookingId);
            
            if (otherBooking != null) {
                // Check if this booking was previously conflicting with the pulled-out booking
                boolean wasConflicting = hasTimeOverlap(pulledOutBooking, otherBooking);
                
                if (wasConflicting && eligibilityRulesEngine.isCarerEligibleForBooking(carer, otherBooking)) {
                    // Check if the booking is still OPEN (not already assigned to someone else)
                    List<EligibleCarerDto> currentEligibleCarers = 
                        viewProjectionService.getEligibleCarersForShift(bookingId);
                    
                    // Only restore if the booking is still available and carer isn't already in the list
                    boolean bookingStillOpen = currentEligibleCarers.stream()
                        .anyMatch(c -> true); // If there are eligible carers, booking is likely still open
                    
                    boolean carerAlreadyEligible = currentEligibleCarers.stream()
                        .anyMatch(c -> c.getCarerId().equals(carerId));
                    
                    if (bookingStillOpen && !carerAlreadyEligible) {
                        // Add carer back to eligible list
                        EligibleCarerDto restoredCarer = createEligibleCarerDto(carer, otherBooking);
                        currentEligibleCarers.add(restoredCarer);
                        viewProjectionService.updateEligibleCarersForShift(bookingId, currentEligibleCarers);
                        
                        // Add booking back to carer's available shifts
                        List<EligibleShiftDto> carerShifts = 
                            viewProjectionService.getAvailableShiftsForCarer(carerId);
                        
                        EligibleShiftDto restoredShift = createEligibleShiftDto(otherBooking);
                        if (carerShifts.stream().noneMatch(s -> s.getBookingId().equals(bookingId))) {
                            carerShifts.add(restoredShift);
                            viewProjectionService.updateAvailableShiftsForCarer(carerId, carerShifts);
                        }
                        
                        log.info("Restored carer eligibility for a previously conflicting booking");
                    }
                }
            }
        }
    }

    private EligibleCarerDto createEligibleCarerDto(EligibilityRulesEngine.CarerProjection carer,
                                                   EligibilityRulesEngine.BookingProjection booking) {
        // Calculate distance for display purposes
        double distance = calculateDistance(carer.getLocation(), booking.getLocation());
        
        return new EligibleCarerDto(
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

    private EligibleShiftDto createEligibleShiftDto(EligibilityRulesEngine.BookingProjection booking) {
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
            null // distance calculated per carer
        );
    }

    private double calculateDistance(String location1, String location2) {
        // Simplified distance calculation - in production use actual geolocation
        if (location1.equals(location2)) {
            return 0.0;
        }
        return Math.random() * 50; // Random distance for demo
    }

    private static java.time.LocalDateTime parseLocalDateTime(Object value, String field) {
        if (value instanceof java.time.LocalDateTime dt) {
            return dt;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                return java.time.LocalDateTime.parse(str);
            } catch (java.time.format.DateTimeParseException e) {
                throw new IllegalArgumentException(field + " must be a valid ISO-8601 LocalDateTime", e);
            }
        }
        throw new IllegalArgumentException(field + " must be a valid ISO-8601 LocalDateTime");
    }
}
