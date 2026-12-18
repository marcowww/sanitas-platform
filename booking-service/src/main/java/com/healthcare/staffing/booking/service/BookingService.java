package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.Booking;
import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import com.healthcare.staffing.booking.dto.BookingResponse;
import com.healthcare.staffing.booking.dto.BookingUpdates;
import com.healthcare.staffing.booking.repository.BookingIdempotencyRecordRepository;
import com.healthcare.staffing.booking.repository.BookingRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.util.IdempotencyKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional
public class BookingService {
    
    private final BookingRepository bookingRepository;
    private final BookingIdempotencyRecordRepository idempotencyRecordRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    
    private static final String BOOKING_EVENTS_TOPIC = "booking-events";
    private static final String OPERATION_BOOK = "BOOK";
    private static final String OPERATION_PULLOUT = "PULLOUT";

    @Autowired
    public BookingService(BookingRepository bookingRepository,
                          BookingIdempotencyRecordRepository idempotencyRecordRepository,
                          KafkaTemplate<String, Object> kafkaTemplate) {
        this.bookingRepository = bookingRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.kafkaTemplate = kafkaTemplate;
    }

    public Booking createBooking(UUID facilityId, String shift, LocalDateTime startTime, 
                               LocalDateTime endTime, String grade, BigDecimal hourlyRate, 
                               String location, String specialRequirements, 
                               List<String> requiredQualifications) {
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new DomainValidationException("endTime must be after startTime");
        }
        BigDecimal normalizedRate = validateAndNormalizeHourlyRate(hourlyRate);
        
        List<String> mutableQualifications = requiredQualifications == null ? null : new ArrayList<>(requiredQualifications);
        Booking booking = new Booking(facilityId, shift, startTime, endTime, grade, 
                                     normalizedRate, location, specialRequirements, mutableQualifications);
        
        Booking savedBooking = bookingRepository.save(booking);
        
        // Emit BookingCreated event
        BookingCreated event = new BookingCreated(
            savedBooking.getId(), facilityId, shift, startTime, endTime,
            grade, normalizedRate, location, specialRequirements, requiredQualifications
        );
        
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
        
        return savedBooking;
    }

    public Booking updateBooking(UUID bookingId, BookingUpdates updates, String modificationReason) {
        if (updates == null) {
            throw new DomainValidationException("updates must not be null");
        }
        Booking booking = bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        if (!booking.canEdit()) {
            throw new DomainConflictException(
                    "Booking can only be updated while OPEN (current status: " + booking.getStatus() + ")");
        }

        LocalDateTime effectiveStartTime = updates.getStartTime() != null ? updates.getStartTime() : booking.getStartTime();
        LocalDateTime effectiveEndTime = updates.getEndTime() != null ? updates.getEndTime() : booking.getEndTime();
        if (updates.getStartTime() != null || updates.getEndTime() != null) {
            if (effectiveStartTime == null || effectiveEndTime == null || !effectiveEndTime.isAfter(effectiveStartTime)) {
                throw new DomainValidationException("endTime must be after startTime");
            }
        }
        
        Map<String, Object> changedFields = new HashMap<>();
        
        if (updates.getShift() != null && !updates.getShift().equals(booking.getShift())) {
            changedFields.put("shift", changeEntry(booking.getShift(), updates.getShift()));
            booking.setShift(updates.getShift());
        }

        if (updates.getStartTime() != null && !updates.getStartTime().equals(booking.getStartTime())) {
            changedFields.put("startTime", changeEntry(booking.getStartTime(), updates.getStartTime()));
            booking.setStartTime(updates.getStartTime());
        }

        if (updates.getEndTime() != null && !updates.getEndTime().equals(booking.getEndTime())) {
            changedFields.put("endTime", changeEntry(booking.getEndTime(), updates.getEndTime()));
            booking.setEndTime(updates.getEndTime());
        }
        
        if (updates.getHourlyRate() != null) {
            BigDecimal newRate = validateAndNormalizeHourlyRate(updates.getHourlyRate());
            if (booking.getHourlyRate() == null || newRate.compareTo(booking.getHourlyRate()) != 0) {
                changedFields.put("hourlyRate", changeEntry(booking.getHourlyRate(), newRate));
                booking.setHourlyRate(newRate);
            }
        }
        
        if (updates.getSpecialRequirements() != null
                && !Objects.equals(updates.getSpecialRequirements(), booking.getSpecialRequirements())) {
            changedFields.put("specialRequirements",
                    changeEntry(booking.getSpecialRequirements(), updates.getSpecialRequirements()));
            booking.setSpecialRequirements(updates.getSpecialRequirements());
        }
        
        if (updates.getLocation() != null && !updates.getLocation().equals(booking.getLocation())) {
            changedFields.put("location", changeEntry(booking.getLocation(), updates.getLocation()));
            booking.setLocation(updates.getLocation());
        }
        
        if (updates.getGrade() != null && !updates.getGrade().equals(booking.getGrade())) {
            changedFields.put("grade", changeEntry(booking.getGrade(), updates.getGrade()));
            booking.setGrade(updates.getGrade());
        }
        
        if (updates.getRequiredQualifications() != null
                && !Objects.equals(updates.getRequiredQualifications(), booking.getRequiredQualifications())) {
            List<String> oldQualifications = booking.getRequiredQualifications() == null
                    ? null : List.copyOf(booking.getRequiredQualifications());
            List<String> newQualifications = List.copyOf(updates.getRequiredQualifications());
            changedFields.put("requiredQualifications",
                    changeEntry(oldQualifications, newQualifications));
            booking.setRequiredQualifications(new ArrayList<>(newQualifications));
        }
        
        if (!changedFields.isEmpty()) {
            Booking savedBooking = bookingRepository.saveAndFlush(booking);
            
            // Emit BookingModified event
            BookingModified event = new BookingModified(
                    bookingId, changedFields, modificationReason != null ? modificationReason : "");
            kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
            
            return savedBooking;
        }
        
        return booking;
    }

    public void cancelBooking(UUID bookingId, String cancellationReason, String cancelledBy) {
        Booking booking = bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        if (!booking.canCancel()) {
            throw new DomainConflictException(
                    "Booking cannot be cancelled from status " + booking.getStatus());
        }

        UUID previouslyAssignedCarerId = booking.getAssignedCarerId();
        booking.setAssignedCarerId(null);
        booking.setAssignmentToken(null);
        booking.setStatus(Booking.BookingStatus.CANCELLED);
        bookingRepository.saveAndFlush(booking);
        
        // Emit BookingCancelled event (preserving former carerId for reconciliation/unblocking)
        BookingCancelled event = new BookingCancelled(
                bookingId, cancellationReason, cancelledBy, previouslyAssignedCarerId);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public void bookCarer(UUID bookingId, UUID carerId, String bookedBy) {
        bookCarer(bookingId, carerId, bookedBy, null);
    }

    public void bookCarer(UUID bookingId, UUID carerId, String bookedBy, String rawIdempotencyKey) {
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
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

        Booking booking = bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));
        
        if (!booking.canBook()) {
            throw new DomainConflictException("Booking is not available for assignment");
        }
        
        booking.setAssignedCarerId(carerId);
        booking.setStatus(Booking.BookingStatus.BOOKED);
        booking.setAssignmentToken(idempotencyKey);
        bookingRepository.saveAndFlush(booking);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new BookingIdempotencyRecord(idempotencyKey, OPERATION_BOOK, bookingId, carerId, fingerprint));
        }
        
        // Emit BookingBooked event
        BookingBooked event = new BookingBooked(bookingId, carerId, bookedBy);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public void pulloutCarer(UUID bookingId, UUID carerId, String pulloutReason, String pulloutBy) {
        pulloutCarer(bookingId, carerId, pulloutReason, pulloutBy, null, null);
    }

    public void pulloutCarer(UUID bookingId, UUID carerId, String pulloutReason, String pulloutBy,
                             String rawIdempotencyKey, String rawExpectedAssignmentToken) {
        String idempotencyKey = IdempotencyKeys.normalizeOptionalStorageKey(rawIdempotencyKey);
        String expectedToken = IdempotencyKeys.normalizeOptionalAssignmentToken(rawExpectedAssignmentToken);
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

        Booking booking = bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        if (!booking.canPullout()) {
            throw new DomainConflictException(
                    "Carer can only be pulled out from a BOOKED booking (current status: " + booking.getStatus() + ")");
        }
        
        if (!carerId.equals(booking.getAssignedCarerId())) {
            throw new DomainConflictException("Carer is not assigned to this booking");
        }

        if (expectedToken != null && !expectedToken.equals(booking.getAssignmentToken())) {
            throw new DomainConflictException("Booking assignment token does not match current assignment");
        }
        
        booking.setAssignedCarerId(null);
        booking.setAssignmentToken(null);
        booking.setStatus(Booking.BookingStatus.OPEN);
        bookingRepository.saveAndFlush(booking);

        if (idempotencyKey != null) {
            idempotencyRecordRepository.saveAndFlush(
                    new BookingIdempotencyRecord(idempotencyKey, OPERATION_PULLOUT, bookingId, carerId, fingerprint));
        }
        
        // Emit BookingPullout event
        BookingPullout event = new BookingPullout(bookingId, carerId, pulloutReason, pulloutBy);
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);
    }

    public Booking completeBooking(UUID bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));

        if (!booking.canComplete()) {
            throw new DomainConflictException(
                    "Only BOOKED bookings can be marked COMPLETED (current status: " + booking.getStatus() + ")");
        }

        booking.setStatus(Booking.BookingStatus.COMPLETED);
        Booking savedBooking = bookingRepository.saveAndFlush(booking);

        // Emit BookingCompleted event so read projections remove the completed shift
        BookingCompleted event = new BookingCompleted(savedBooking.getId(), savedBooking.getAssignedCarerId());
        kafkaTemplate.send(BOOKING_EVENTS_TOPIC, event.getBookingId().toString(), event);

        return savedBooking;
    }

    @Transactional(readOnly = true)
    public Booking getBooking(UUID bookingId) {
        return bookingRepository.findById(bookingId)
            .orElseThrow(() -> new ResourceNotFoundException("Booking not found: " + bookingId));
    }

    @Transactional(readOnly = true)
    public PageResponse<BookingResponse> getBookings(int page, int size) {
        PageResponse.validatePagination(page, size);
        Page<Booking> result = bookingRepository.findAll(
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.ASC, "id"))));
        List<BookingResponse> items = result.getContent().stream()
                .map(BookingResponse::from)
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

    private static Map<String, Object> changeEntry(Object oldValue, Object newValue) {
        Map<String, Object> entry = new HashMap<>();
        entry.put("old", oldValue);
        entry.put("new", newValue);
        return entry;
    }
}
