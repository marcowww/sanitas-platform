package com.healthcare.staffing.viewmaintenance;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.carer.CarerUpdated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.viewmaintenance.eventhandler.BookingEventHandler;
import com.healthcare.staffing.viewmaintenance.eventhandler.CarerEventHandler;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SyntheticEventFlowIntegrationTest {

    private static final String TYPE_MAPPING =
            "BookingCreated:com.healthcare.staffing.shared.events.booking.BookingCreated," +
            "BookingModified:com.healthcare.staffing.shared.events.booking.BookingModified," +
            "BookingCancelled:com.healthcare.staffing.shared.events.booking.BookingCancelled," +
            "BookingBooked:com.healthcare.staffing.shared.events.booking.BookingBooked," +
            "BookingPullout:com.healthcare.staffing.shared.events.booking.BookingPullout," +
            "BookingCompleted:com.healthcare.staffing.shared.events.booking.BookingCompleted," +
            "NewCarer:com.healthcare.staffing.shared.events.carer.NewCarer," +
            "CarerUpdated:com.healthcare.staffing.shared.events.carer.CarerUpdated";

    @Test
    void syntheticKafkaJackson3RoundTripAndProjectionLifecycle() {
        Map<String, String> redisStore = new ConcurrentHashMap<>();
        ViewProjectionService projectionService = new ViewProjectionService(inMemoryRedisTemplate(redisStore), JsonMapper.builder().build());
        EligibilityRulesEngine rulesEngine = new EligibilityRulesEngine();
        CarerEventHandler carerEventHandler = new CarerEventHandler(projectionService, rulesEngine);
        BookingEventHandler bookingEventHandler = new BookingEventHandler(projectionService, rulesEngine);

        try (JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>();
             JacksonJsonDeserializer<Object> deserializer = new JacksonJsonDeserializer<>()) {

            serializer.configure(Map.of("spring.json.type.mapping", TYPE_MAPPING), false);
            deserializer.configure(Map.of(
                    "spring.json.type.mapping", TYPE_MAPPING,
                    "spring.json.trusted.packages", "com.healthcare.staffing.shared.events"
            ), false);

            UUID eligibleCarerId = UUID.randomUUID();
            UUID ineligibleCarerId = UUID.randomUUID();
            UUID bookingId = UUID.randomUUID();
            UUID overlappingBookingId = UUID.randomUUID();
            UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");

            NewCarer eligibleCarer = new NewCarer(
                    eligibleCarerId, "Synthetic", "Nurse", "eligible@example.test", "+440000000001",
                    "London", "RN", List.of("BLS", "ACLS"), "CITIZEN", 50);
            NewCarer ineligibleCarer = new NewCarer(
                    ineligibleCarerId, "Synthetic", "Assistant", "ineligible@example.test", "+440000000002",
                    "London", "HCA", List.of("BLS"), "CITIZEN", 50);

            carerEventHandler.handleCarerEvent(roundTrip("carer-events", eligibleCarerId.toString(), eligibleCarer, serializer, deserializer));
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", ineligibleCarerId.toString(), ineligibleCarer, serializer, deserializer));

            LocalDateTime start = LocalDateTime.of(2027, 2, 10, 8, 0);
            LocalDateTime end = LocalDateTime.of(2027, 2, 10, 16, 0);

            BookingCreated primaryShift = new BookingCreated(
                    bookingId, facilityId, "DAY", start, end,
                    "RN", new BigDecimal("35.00"), "London", "Synthetic shift", List.of("BLS"));
            BookingCreated overlappingShift = new BookingCreated(
                    overlappingBookingId, facilityId, "DAY", start.plusHours(2), end.plusHours(2),
                    "RN", new BigDecimal("36.50"), "London", "Overlapping synthetic shift", List.of("BLS"));

            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(), primaryShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", overlappingBookingId.toString(), overlappingShift, serializer, deserializer));

            List<EligibleCarerDto> eligibleCarers = projectionService.getEligibleCarersForShift(bookingId);
            assertEquals(1, eligibleCarers.size());
            assertEquals(eligibleCarerId, eligibleCarers.getFirst().getCarerId());

            List<EligibleShiftDto> ineligibleShifts = projectionService.getAvailableShiftsForCarer(ineligibleCarerId);
            assertTrue(ineligibleShifts.isEmpty());

            BookingModified rateUpdate = new BookingModified(
                    bookingId,
                    Map.of("hourlyRate", Map.of("old", new BigDecimal("35.00"), "new", new BigDecimal("38.75"))),
                    "synthetic rate test");
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(), rateUpdate, serializer, deserializer));
            assertEquals(new BigDecimal("38.75"), projectionService.getBookingData(bookingId).getHourlyRate());

            BookingBooked bookedEvent = new BookingBooked(bookingId, eligibleCarerId, "synthetic-admin");
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(), bookedEvent, serializer, deserializer));

            List<EligibleShiftDto> carerShiftsAfterBooking = projectionService.getAvailableShiftsForCarer(eligibleCarerId);
            assertEquals(1, carerShiftsAfterBooking.size());
            assertEquals(bookingId, carerShiftsAfterBooking.getFirst().getBookingId());
            assertEquals("BOOKED", carerShiftsAfterBooking.getFirst().getStatus());
            assertTrue(projectionService.getEligibleCarersForShift(overlappingBookingId).isEmpty());
        }
    }

    @Test
    void bookedCarerSurvivesSuspensionAndReactivationAndCompletedShiftDoesNotResurface() {
        Map<String, String> redisStore = new ConcurrentHashMap<>();
        ViewProjectionService projectionService = new ViewProjectionService(inMemoryRedisTemplate(redisStore), JsonMapper.builder().build());
        EligibilityRulesEngine rulesEngine = new EligibilityRulesEngine();
        CarerEventHandler carerEventHandler = new CarerEventHandler(projectionService, rulesEngine);
        BookingEventHandler bookingEventHandler = new BookingEventHandler(projectionService, rulesEngine);

        try (JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>();
             JacksonJsonDeserializer<Object> deserializer = new JacksonJsonDeserializer<>()) {

            serializer.configure(Map.of("spring.json.type.mapping", TYPE_MAPPING), false);
            deserializer.configure(Map.of(
                    "spring.json.type.mapping", TYPE_MAPPING,
                    "spring.json.trusted.packages", "com.healthcare.staffing.shared.events"
            ), false);

            UUID carerId = UUID.randomUUID();
            UUID bookedShiftId = UUID.randomUUID();
            UUID openShiftId = UUID.randomUUID();
            UUID cancelledShiftId = UUID.randomUUID();
            UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");

            NewCarer carer = new NewCarer(
                    carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000010",
                    "London", "RN", List.of("BLS"), "CITIZEN", 50);
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), carer, serializer, deserializer));

            LocalDateTime dayStart = LocalDateTime.of(2027, 6, 1, 8, 0);
            LocalDateTime dayEnd = LocalDateTime.of(2027, 6, 1, 16, 0);
            BookingCreated bookedShift = new BookingCreated(
                    bookedShiftId, facilityId, "DAY", dayStart, dayEnd,
                    "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));
            BookingCreated openShift = new BookingCreated(
                    openShiftId, facilityId, "EVENING", dayEnd, dayEnd.plusHours(4),
                    "RN", new BigDecimal("38.00"), "London", null, List.of("BLS"));
            BookingCreated cancelledShift = new BookingCreated(
                    cancelledShiftId, facilityId, "NEXT_DAY", dayStart.plusDays(1), dayEnd.plusDays(1),
                    "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"));

            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookedShiftId.toString(), bookedShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", openShiftId.toString(), openShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", cancelledShiftId.toString(), cancelledShift, serializer, deserializer));

            // Book the primary shift
            bookingEventHandler.handleBookingEvent(roundTrip(
                    "booking-events", bookedShiftId.toString(),
                    new BookingBooked(bookedShiftId, carerId, "scheduler"), serializer, deserializer));

            // Suspend carer: CarerData and BOOKED shift stay; OPEN shifts are removed
            CarerUpdated suspendEvent = new CarerUpdated(
                    carerId, Map.of("status", Map.of("old", "ACTIVE", "new", "SUSPENDED")), "Compliance hold");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), suspendEvent, serializer, deserializer));

            EligibilityRulesEngine.CarerProjection cachedAfterSuspend = projectionService.getCarerData(carerId);
            assertNotNull(cachedAfterSuspend);
            assertEquals("SUSPENDED", cachedAfterSuspend.getStatus());
            List<EligibleShiftDto> shiftsWhileSuspended = projectionService.getAvailableShiftsForCarer(carerId);
            assertEquals(1, shiftsWhileSuspended.size());
            assertEquals(bookedShiftId, shiftsWhileSuspended.getFirst().getBookingId());
            assertEquals("BOOKED", shiftsWhileSuspended.getFirst().getStatus());
            assertTrue(projectionService.getEligibleCarersForShift(openShiftId).isEmpty());

            // Reactivate carer: cached CarerData is still present, so reactivation restores OPEN shifts and keeps BOOKED shift
            CarerUpdated reactivateEvent = new CarerUpdated(
                    carerId, Map.of("status", Map.of("old", "SUSPENDED", "new", "ACTIVE")), "Cleared");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), reactivateEvent, serializer, deserializer));

            assertEquals("ACTIVE", projectionService.getCarerData(carerId).getStatus());
            List<EligibleShiftDto> shiftsAfterReactivate = projectionService.getAvailableShiftsForCarer(carerId);
            assertEquals(3, shiftsAfterReactivate.size());
            assertTrue(shiftsAfterReactivate.stream()
                    .anyMatch(s -> bookedShiftId.equals(s.getBookingId()) && "BOOKED".equals(s.getStatus())));
            assertTrue(shiftsAfterReactivate.stream()
                    .anyMatch(s -> openShiftId.equals(s.getBookingId()) && "OPEN".equals(s.getStatus())));
            assertEquals(1, projectionService.getEligibleCarersForShift(openShiftId).size());

            // Complete the booked shift: projection is removed and does NOT resurface on later carer updates
            BookingCompleted completedEvent = new BookingCompleted(bookedShiftId, carerId);
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookedShiftId.toString(), completedEvent, serializer, deserializer));

            assertNull(projectionService.getBookingData(bookedShiftId));
            assertTrue(projectionService.getAvailableShiftsForCarer(carerId).stream()
                    .noneMatch(s -> bookedShiftId.equals(s.getBookingId())));

            // Trigger another significant carer update and verify completed booking never resurfaces as OPEN
            CarerUpdated travelUpdate = new CarerUpdated(
                    carerId, Map.of("maxTravelDistance", Map.of("old", 50, "new", 60)), "Updated radius");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), travelUpdate, serializer, deserializer));

            assertTrue(projectionService.getAvailableShiftsForCarer(carerId).stream()
                    .noneMatch(s -> bookedShiftId.equals(s.getBookingId())));

            // Cancel event preserves previouslyAssignedCarerId across Kafka Jackson 3 round-trip
            BookingCancelled cancelledEvent = new BookingCancelled(cancelledShiftId, "Ward closed", "manager", carerId);
            ConsumerRecord<String, Object> cancelledRecord = roundTrip(
                    "booking-events", cancelledShiftId.toString(), cancelledEvent, serializer, deserializer);
            BookingCancelled deserializedCancel = assertInstanceOf(BookingCancelled.class, cancelledRecord.value());
            assertEquals(carerId, deserializedCancel.getPreviouslyAssignedCarerId());
            bookingEventHandler.handleBookingEvent(cancelledRecord);
            assertNull(projectionService.getBookingData(cancelledShiftId));
        }
    }

    private ConsumerRecord<String, Object> roundTrip(
            String topic,
            String key,
            Object payload,
            JacksonJsonSerializer<Object> serializer,
            JacksonJsonDeserializer<Object> deserializer) {
        RecordHeaders headers = new RecordHeaders();
        byte[] serialized = serializer.serialize(topic, headers, payload);
        Object deserialized = deserializer.deserialize(topic, headers, serialized);
        assertEquals(payload.getClass(), deserialized.getClass());
        return new ConsumerRecord<>(topic, 0, 0L, key, deserialized);
    }

    @SuppressWarnings("unchecked")
    private RedisTemplate<String, String> inMemoryRedisTemplate(Map<String, String> store) {
        RedisTemplate<String, String> template = mock(RedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(template.delete(anyString())).thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);
        when(template.keys(anyString())).thenAnswer(inv -> {
            String pattern = inv.getArgument(0);
            String prefix = pattern.endsWith("*") ? pattern.substring(0, pattern.length() - 1) : pattern;
            Set<String> matched = store.keySet().stream()
                    .filter(k -> k.startsWith(prefix))
                    .collect(Collectors.toSet());
            return matched;
        });
        return template;
    }
}
