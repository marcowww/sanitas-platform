package com.healthcare.staffing.viewmaintenance;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.viewmaintenance.eventhandler.BookingEventHandler;
import com.healthcare.staffing.viewmaintenance.eventhandler.CarerEventHandler;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ProjectionMutationLock;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
            "CarerUpdated:com.healthcare.staffing.shared.events.carer.CarerUpdated," +
            "CarerDeleted:com.healthcare.staffing.shared.events.carer.CarerDeleted";

    @Test
    void syntheticKafkaJackson3RoundTripPiiFreeHashProjectionLifecycleAndErasure() {
        InMemoryHashRedis redis = new InMemoryHashRedis();
        ViewProjectionService projectionService = new ViewProjectionService(redis.template, JsonMapper.builder().build());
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

            UUID orgA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
            UUID orgB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
            UUID eligibleCarerId = UUID.randomUUID();
            UUID secondEligibleCarerId = UUID.randomUUID();
            UUID ineligibleCarerId = UUID.randomUUID();
            UUID otherOrgCarerId = UUID.randomUUID();
            UUID bookingId = UUID.randomUUID();
            UUID overlappingBookingId = UUID.randomUUID();
            UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");

            NewCarer eligibleCarer = new NewCarer(
                    eligibleCarerId, orgA, "Synthetic", "Nurse",
                    "London", "RN", List.of("BLS", "ACLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1");
            NewCarer ineligibleCarer = new NewCarer(
                    ineligibleCarerId, orgA, "Synthetic", "Assistant",
                    "London", "HCA", List.of("BLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1");
            NewCarer otherOrgCarer = new NewCarer(
                    otherOrgCarerId, orgB, "OtherOrg", "Nurse",
                    "London", "RN", List.of("BLS", "ACLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-2");

            carerEventHandler.handleCarerEvent(roundTrip("carer-events", eligibleCarerId.toString(), eligibleCarer, serializer, deserializer));
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", ineligibleCarerId.toString(), ineligibleCarer, serializer, deserializer));
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", otherOrgCarerId.toString(), otherOrgCarer, serializer, deserializer));

            Instant start= Instant.parse("2027-02-10T08:00:00Z");
            Instant end= Instant.parse("2027-02-10T16:00:00Z");

            BookingCreated primaryShift = new BookingCreated(
                    bookingId, orgA, facilityId, "DAY", start, end,
                    "RN", new BigDecimal("35.00"), "London", "Synthetic shift", List.of("BLS"), 0L, "admin-sub-1");
            BookingCreated overlappingShift = new BookingCreated(
                    overlappingBookingId, orgA, facilityId, "DAY", start.plus(java.time.Duration.ofHours(2)), end.plus(java.time.Duration.ofHours(2)),
                    "RN", new BigDecimal("36.50"), "London", "Overlapping synthetic shift", List.of("BLS"), 0L, "admin-sub-1");

            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(), primaryShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", overlappingBookingId.toString(), overlappingShift, serializer, deserializer));

            List<EligibleCarerDto> eligibleCarers = projectionService.getEligibleCarersForShift(bookingId);
            assertEquals(1, eligibleCarers.size());
            assertEquals(eligibleCarerId, eligibleCarers.getFirst().getCarerId());
            assertTrue(projectionService.getAvailableShiftsForCarer(otherOrgCarerId).isEmpty());
            assertTrue(projectionService.getAvailableShiftsForCarer(ineligibleCarerId).isEmpty());

            // Verify Redis projections store zero email, phone, or visaStatus fields (PF-35 / #61, RM-15 / #53)
            String allRedisJson = redis.dumpAllJson();
            assertFalse(allRedisJson.contains("\"email\""));
            assertFalse(allRedisJson.contains("\"phone\""));
            assertFalse(allRedisJson.contains("\"visaStatus\""));

            // Display-only booking & carer edits persist to source data AND active projections (RM-02 / #2)
            BookingChanges displayBookingChanges = new BookingChanges();
            displayBookingChanges.setShift("LONG_DAY");
            displayBookingChanges.setHourlyRate(new BigDecimal("38.75"));
            displayBookingChanges.setSpecialRequirements("Updated ward notes");
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(),
                    new BookingModified(bookingId, displayBookingChanges, "rate+notes", 1L, "admin-sub-1"),
                    serializer, deserializer));
            assertEquals("LONG_DAY", projectionService.getBookingData(bookingId).getShift());
            assertEquals(new BigDecimal("38.75"), projectionService.getAvailableShiftForCarer(eligibleCarerId, bookingId).getHourlyRate());
            assertEquals("Updated ward notes", projectionService.getAvailableShiftForCarer(eligibleCarerId, bookingId).getSpecialRequirements());

            CarerChanges nameChanges = new CarerChanges();
            nameChanges.setFirstName("UpdatedFirst");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", eligibleCarerId.toString(),
                    new CarerUpdated(eligibleCarerId, nameChanges, "name edit", 1L, "carer-sub-1"),
                    serializer, deserializer));
            assertEquals("UpdatedFirst", projectionService.getEligibleCarerForShift(bookingId, eligibleCarerId).getFirstName());

            // Book primaryShift to eligibleCarerId -> overlappingShift now has ZERO eligible carers!
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(),
                    new BookingBooked(bookingId, eligibleCarerId, 2L, "synthetic-admin"), serializer, deserializer));

            assertEquals("BOOKED", projectionService.getBookingData(bookingId).getStatus());
            assertTrue(projectionService.getEligibleCarersForShift(bookingId).isEmpty());
            assertTrue(projectionService.getEligibleCarersForShift(overlappingBookingId).isEmpty());
            List<EligibleShiftDto> carerShiftsAfterBooking = projectionService.getAvailableShiftsForCarer(eligibleCarerId);
            assertEquals(1, carerShiftsAfterBooking.size());
            assertEquals("BOOKED", carerShiftsAfterBooking.getFirst().getStatus());

            // A newly created eligible carer MUST NOT see the already-BOOKED primaryShift (RM-06 / #44)
            NewCarer secondCarer = new NewCarer(
                    secondEligibleCarerId, orgA, "Second", "Nurse",
                    "London", "RN", List.of("BLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", secondEligibleCarerId.toString(), secondCarer, serializer, deserializer));
            assertNull(projectionService.getAvailableShiftForCarer(secondEligibleCarerId, bookingId),
                    "New carer must never see an already-BOOKED shift");
            assertNotNull(projectionService.getAvailableShiftForCarer(secondEligibleCarerId, overlappingBookingId));

            // Remove secondCarer so overlappingShift has 0 eligible carers again, then pullout eligibleCarerId (RM-07 / #5)
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", secondEligibleCarerId.toString(),
                    new CarerDeleted(secondEligibleCarerId, orgA, 1L, "admin-sub-1"), serializer, deserializer));
            assertTrue(projectionService.getEligibleCarersForShift(overlappingBookingId).isEmpty());

            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookingId.toString(),
                    new BookingPullout(bookingId, eligibleCarerId, "Sick", 3L, "carer-sub-1"), serializer, deserializer));

            // Both primaryShift (reopened) and overlappingShift (which had 0 eligible carers!) are restored!
            assertEquals("OPEN", projectionService.getBookingData(bookingId).getStatus());
            assertEquals(2, projectionService.getAvailableShiftsForCarer(eligibleCarerId).size());
            assertEquals(1, projectionService.getEligibleCarersForShift(overlappingBookingId).size());

            // CarerDeleted purges CarerData, AvailableShiftsPerCarer, and EligibleCarersPerShift entries
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", eligibleCarerId.toString(),
                    new CarerDeleted(eligibleCarerId, orgA, 2L, "admin-sub-1"), serializer, deserializer));

            assertNull(projectionService.getCarerData(eligibleCarerId));
            assertTrue(projectionService.getAvailableShiftsForCarer(eligibleCarerId).isEmpty());
            assertTrue(projectionService.getEligibleCarersForShift(bookingId).isEmpty());
            assertTrue(projectionService.isCarerDeleted(eligibleCarerId));

            // Late booking write carrying stale snapshot of erased carer cannot resurrect them
            UUID lateBookingId = UUID.randomUUID();
            BookingCreated lateShift = new BookingCreated(
                    lateBookingId, orgA, facilityId, "NIGHT", start.plus(java.time.Duration.ofDays(1)), end.plus(java.time.Duration.ofDays(1)),
                    "RN", new BigDecimal("40.00"), "London", null, List.of("BLS"), 0L, "admin-sub-1");
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", lateBookingId.toString(), lateShift, serializer, deserializer));
            projectionService.putEligibleCarerForShift(lateBookingId, new EligibleCarerDto(
                    eligibleCarerId, orgA, "Synthetic", "Nurse", "London", "RN", List.of("BLS"), 50, 0.0, true));
            assertTrue(projectionService.getEligibleCarersForShift(lateBookingId).isEmpty());
            verify(redis.template, never()).keys(anyString());
        }
    }

    @Test
    void concurrentBookingCreatedEventsForSameCarerLoseZeroProjections() throws Exception {
        InMemoryHashRedis redis = new InMemoryHashRedis();
        ViewProjectionService projectionService = new ViewProjectionService(redis.template, JsonMapper.builder().build());
        EligibilityRulesEngine rulesEngine = new EligibilityRulesEngine();
        CarerEventHandler carerEventHandler = new CarerEventHandler(projectionService, rulesEngine);
        BookingEventHandler bookingEventHandler = new BookingEventHandler(projectionService, rulesEngine);

        UUID orgA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID carerId = UUID.randomUUID();

        carerEventHandler.handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(),
                new NewCarer(carerId, orgA, "Concurrent", "Nurse", "London", "RN", List.of("BLS"),
                        WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1")));

        int bookingCount = 12;
        ExecutorService pool = Executors.newFixedThreadPool(bookingCount);
        CountDownLatch ready = new CountDownLatch(bookingCount);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < bookingCount; i++) {
                int dayOffset = i + 1;
                UUID bookingId = UUID.randomUUID();
                BookingCreated event = new BookingCreated(
                        bookingId, orgA, facilityId, "DAY",
                        LocalDateTime.of(2027, 7, dayOffset, 8, 0).toInstant(java.time.ZoneOffset.UTC),
                        LocalDateTime.of(2027, 7, dayOffset, 16, 0).toInstant(java.time.ZoneOffset.UTC),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-sub-1");
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    bookingEventHandler.handleBookingEvent(
                            new ConsumerRecord<>("booking-events", 0, 0, bookingId.toString(), event));
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(bookingCount, projectionService.getAvailableShiftsForCarer(carerId).size(),
                "All concurrently created bookings must survive in AvailableShiftsPerCarer without lost updates (RM-04)");
    }

    @Test
    void sharedProjectionLockPreventsCarerUpdateRacingWithBookingBookedOrCancelled() throws Exception {
        InMemoryHashRedis redis = new InMemoryHashRedis();
        ViewProjectionService projectionService = new ViewProjectionService(redis.template, JsonMapper.builder().build());
        EligibilityRulesEngine rulesEngine = new EligibilityRulesEngine();
        ProjectionMutationLock sharedLock = new ProjectionMutationLock();
        CarerEventHandler carerEventHandler = new CarerEventHandler(projectionService, rulesEngine, sharedLock);
        BookingEventHandler bookingEventHandler = new BookingEventHandler(projectionService, rulesEngine, sharedLock);

        UUID orgA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID carerId = UUID.randomUUID();
        UUID bookedShiftId = UUID.randomUUID();
        UUID cancelledShiftId = UUID.randomUUID();

        carerEventHandler.handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(),
                new NewCarer(carerId, orgA, "Race", "Nurse", "London", "RN", List.of("BLS"),
                        WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-1")));
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, bookedShiftId.toString(),
                new BookingCreated(bookedShiftId, orgA, facilityId, "DAY",
                        Instant.parse("2027-08-01T08:00:00Z"), Instant.parse("2027-08-01T16:00:00Z"),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-1")));
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 1, cancelledShiftId.toString(),
                new BookingCreated(cancelledShiftId, orgA, facilityId, "DAY",
                        Instant.parse("2027-08-02T08:00:00Z"), Instant.parse("2027-08-02T16:00:00Z"),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-1")));

        // Hammer CarerUpdated concurrently with BookingBooked and BookingCancelled under the shared lock
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<?> bookFuture = pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 2, bookedShiftId.toString(),
                        new BookingBooked(bookedShiftId, carerId, 1L, "admin-1")));
            });
            Future<?> cancelFuture = pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 3, cancelledShiftId.toString(),
                        new BookingCancelled(cancelledShiftId, "Cancelled", null, 1L, "admin-1")));
            });
            Future<?> carerUpdate1 = pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                CarerChanges c = new CarerChanges();
                c.setMaxTravelDistance(45);
                carerEventHandler.handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 1, carerId.toString(),
                        new CarerUpdated(carerId, c, "radius", 1L, "admin-1")));
            });
            Future<?> carerUpdate2 = pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                CarerChanges c = new CarerChanges();
                c.setMaxTravelDistance(40);
                carerEventHandler.handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 2, carerId.toString(),
                        new CarerUpdated(carerId, c, "radius2", 2L, "admin-1")));
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            bookFuture.get(10, TimeUnit.SECONDS);
            cancelFuture.get(10, TimeUnit.SECONDS);
            carerUpdate1.get(10, TimeUnit.SECONDS);
            carerUpdate2.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        // Booked shift must remain BOOKED (never dropped or reverted to OPEN), cancelled shift must be gone
        EligibleShiftDto bookedEntry = projectionService.getAvailableShiftForCarer(carerId, bookedShiftId);
        assertNotNull(bookedEntry, "BOOKED shift must never disappear after concurrent CarerUpdated");
        assertEquals("BOOKED", bookedEntry.getStatus());
        assertNull(projectionService.getAvailableShiftForCarer(carerId, cancelledShiftId),
                "Cancelled shift must never resurrect as OPEN after concurrent CarerUpdated");
        assertTrue(projectionService.getEligibleCarersForShift(cancelledShiftId).isEmpty());
    }

    @Test
    void cancellingBookedShiftRestoresOverlappingOpenShiftForPreviouslyAssignedCarer() {
        InMemoryHashRedis redis = new InMemoryHashRedis();
        ViewProjectionService projectionService = new ViewProjectionService(redis.template, JsonMapper.builder().build());
        EligibilityRulesEngine rulesEngine = new EligibilityRulesEngine();
        ProjectionMutationLock sharedLock = new ProjectionMutationLock();
        CarerEventHandler carerEventHandler = new CarerEventHandler(projectionService, rulesEngine, sharedLock);
        BookingEventHandler bookingEventHandler = new BookingEventHandler(projectionService, rulesEngine, sharedLock);

        UUID orgA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID carerId = UUID.randomUUID();
        UUID primaryShiftId = UUID.randomUUID();
        UUID overlappingOpenShiftId = UUID.randomUUID();

        carerEventHandler.handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(),
                new NewCarer(carerId, orgA, "Cancel", "Restore", "London", "RN", List.of("BLS"),
                        WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-1")));
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 0, primaryShiftId.toString(),
                new BookingCreated(primaryShiftId, orgA, facilityId, "DAY",
                        Instant.parse("2027-09-01T08:00:00Z"), Instant.parse("2027-09-01T16:00:00Z"),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-1")));
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 1, overlappingOpenShiftId.toString(),
                new BookingCreated(overlappingOpenShiftId, orgA, facilityId, "LATE",
                        Instant.parse("2027-09-01T12:00:00Z"), Instant.parse("2027-09-01T20:00:00Z"),
                        "RN", new BigDecimal("36.00"), "London", null, List.of("BLS"), 0L, "admin-1")));

        // Book primary shift -> carer removed from overlapping OPEN shift
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 2, primaryShiftId.toString(),
                new BookingBooked(primaryShiftId, carerId, 1L, "admin-1")));
        assertTrue(projectionService.getEligibleCarersForShift(overlappingOpenShiftId).isEmpty());
        assertNull(projectionService.getAvailableShiftForCarer(carerId, overlappingOpenShiftId));

        // Cancel the BOOKED primary shift -> overlapping OPEN shift is restored for the freed carer
        bookingEventHandler.handleBookingEvent(new ConsumerRecord<>("booking-events", 0, 3, primaryShiftId.toString(),
                new BookingCancelled(primaryShiftId, "Ward closed", carerId, 2L, "admin-1")));
        assertNull(projectionService.getAvailableShiftForCarer(carerId, primaryShiftId));
        assertNotNull(projectionService.getAvailableShiftForCarer(carerId, overlappingOpenShiftId),
                "Cancelling a BOOKED shift must restore overlapping OPEN shifts for the freed carer");
        assertEquals(1, projectionService.getEligibleCarersForShift(overlappingOpenShiftId).size());
    }

    @Test
    void bookedCarerSurvivesSuspensionAndReactivationAndCompletedShiftDoesNotResurface() {
        InMemoryHashRedis redis = new InMemoryHashRedis();
        ViewProjectionService projectionService = new ViewProjectionService(redis.template, JsonMapper.builder().build());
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

            UUID orgA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
            UUID carerId = UUID.randomUUID();
            UUID bookedShiftId = UUID.randomUUID();
            UUID openShiftId = UUID.randomUUID();
            UUID cancelledShiftId = UUID.randomUUID();
            UUID facilityId = UUID.fromString("11111111-1111-1111-1111-111111111111");

            NewCarer carer = new NewCarer(
                    carerId, orgA, "Synthetic", "Nurse",
                    "London", "RN", List.of("BLS"), WorkAuthorization.UNRESTRICTED, 50, "ACTIVE", 0L, "admin-sub-1");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), carer, serializer, deserializer));

            Instant dayStart= Instant.parse("2027-06-01T08:00:00Z");
            Instant dayEnd= Instant.parse("2027-06-01T16:00:00Z");
            BookingCreated bookedShift = new BookingCreated(
                    bookedShiftId, orgA, facilityId, "DAY", dayStart, dayEnd,
                    "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-sub-1");
            BookingCreated openShift = new BookingCreated(
                    openShiftId, orgA, facilityId, "EVENING", dayEnd, dayEnd.plus(java.time.Duration.ofHours(4)),
                    "RN", new BigDecimal("38.00"), "London", null, List.of("BLS"), 0L, "admin-sub-1");
            BookingCreated cancelledShift = new BookingCreated(
                    cancelledShiftId, orgA, facilityId, "NEXT_DAY", dayStart.plus(java.time.Duration.ofDays(1)), dayEnd.plus(java.time.Duration.ofDays(1)),
                    "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "admin-sub-1");

            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookedShiftId.toString(), bookedShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", openShiftId.toString(), openShift, serializer, deserializer));
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", cancelledShiftId.toString(), cancelledShift, serializer, deserializer));

            bookingEventHandler.handleBookingEvent(roundTrip(
                    "booking-events", bookedShiftId.toString(),
                    new BookingBooked(bookedShiftId, carerId, 1L, "scheduler"), serializer, deserializer));

            CarerChanges suspendChanges = new CarerChanges();
            suspendChanges.setStatus("SUSPENDED");
            CarerUpdated suspendEvent = new CarerUpdated(carerId, suspendChanges, "Compliance hold", 1L, "admin-sub-1");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), suspendEvent, serializer, deserializer));

            EligibilityRulesEngine.CarerProjection cachedAfterSuspend = projectionService.getCarerData(carerId);
            assertNotNull(cachedAfterSuspend);
            assertEquals("SUSPENDED", cachedAfterSuspend.getStatus());
            List<EligibleShiftDto> shiftsWhileSuspended = projectionService.getAvailableShiftsForCarer(carerId);
            assertEquals(1, shiftsWhileSuspended.size());
            assertEquals(bookedShiftId, shiftsWhileSuspended.getFirst().getBookingId());
            assertEquals("BOOKED", shiftsWhileSuspended.getFirst().getStatus());
            assertTrue(projectionService.getEligibleCarersForShift(openShiftId).isEmpty());

            CarerChanges reactivateChanges = new CarerChanges();
            reactivateChanges.setStatus("ACTIVE");
            CarerUpdated reactivateEvent = new CarerUpdated(carerId, reactivateChanges, "Cleared", 2L, "admin-sub-1");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), reactivateEvent, serializer, deserializer));

            assertEquals("ACTIVE", projectionService.getCarerData(carerId).getStatus());
            List<EligibleShiftDto> shiftsAfterReactivate = projectionService.getAvailableShiftsForCarer(carerId);
            assertEquals(3, shiftsAfterReactivate.size());
            assertTrue(shiftsAfterReactivate.stream()
                    .anyMatch(s -> bookedShiftId.equals(s.getBookingId()) && "BOOKED".equals(s.getStatus())));
            assertTrue(shiftsAfterReactivate.stream()
                    .anyMatch(s -> openShiftId.equals(s.getBookingId()) && "OPEN".equals(s.getStatus())));
            assertEquals(1, projectionService.getEligibleCarersForShift(openShiftId).size());

            BookingCompleted completedEvent = new BookingCompleted(bookedShiftId, carerId, 2L, "fm-sub-1");
            bookingEventHandler.handleBookingEvent(roundTrip("booking-events", bookedShiftId.toString(), completedEvent, serializer, deserializer));

            assertNull(projectionService.getBookingData(bookedShiftId));
            assertTrue(projectionService.getAvailableShiftsForCarer(carerId).stream()
                    .noneMatch(s -> bookedShiftId.equals(s.getBookingId())));

            CarerChanges travelChanges = new CarerChanges();
            travelChanges.setMaxTravelDistance(60);
            CarerUpdated travelUpdate = new CarerUpdated(carerId, travelChanges, "Updated radius", 3L, "carer-sub-1");
            carerEventHandler.handleCarerEvent(roundTrip("carer-events", carerId.toString(), travelUpdate, serializer, deserializer));

            assertTrue(projectionService.getAvailableShiftsForCarer(carerId).stream()
                    .noneMatch(s -> bookedShiftId.equals(s.getBookingId())));

            BookingCancelled cancelledEvent = new BookingCancelled(cancelledShiftId, "Ward closed", carerId, 1L, "manager");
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

    private static final class InMemoryHashRedis {
        private final Map<String, String> values = new ConcurrentHashMap<>();
        private final Map<String, Map<Object, Object>> hashes = new ConcurrentHashMap<>();
        private final Map<String, Set<String>> sets = new ConcurrentHashMap<>();
        final RedisTemplate<String, String> template;

        @SuppressWarnings("unchecked")
        InMemoryHashRedis() {
            this.template = mock(RedisTemplate.class);
            ValueOperations<String, String> valueOps = mock(ValueOperations.class);
            HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
            SetOperations<String, String> setOps = mock(SetOperations.class);

            lenient().when(template.opsForValue()).thenReturn(valueOps);
            lenient().when(template.opsForHash()).thenReturn(hashOps);
            lenient().when(template.opsForSet()).thenReturn(setOps);

            lenient().doAnswer(inv -> {
                values.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString());
            lenient().doAnswer(inv -> {
                values.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
            lenient().when(valueOps.get(anyString())).thenAnswer(inv -> values.get(inv.getArgument(0)));

            lenient().doAnswer(inv -> {
                hashes.computeIfAbsent(inv.getArgument(0), k -> new ConcurrentHashMap<>())
                        .put(inv.getArgument(1), inv.getArgument(2));
                return null;
            }).when(hashOps).put(anyString(), any(), any());
            lenient().when(hashOps.get(anyString(), any())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? null : map.get(inv.getArgument(1));
            });
            lenient().when(hashOps.entries(anyString())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? Map.of() : Map.copyOf(map);
            });
            lenient().when(hashOps.keys(anyString())).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                return map == null ? Set.of() : Set.copyOf(map.keySet());
            });
            lenient().when(hashOps.delete(anyString(), any(Object[].class))).thenAnswer(inv -> {
                Map<Object, Object> map = hashes.get(inv.getArgument(0));
                if (map == null) {
                    return 0L;
                }
                long removed = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof Object[] arr) {
                        for (Object item : arr) {
                            if (map.remove(item) != null) removed++;
                        }
                    } else if (map.remove(arg) != null) {
                        removed++;
                    }
                }
                return removed;
            });

            lenient().when(setOps.add(anyString(), any(String[].class))).thenAnswer(inv -> {
                Set<String> set = sets.computeIfAbsent(inv.getArgument(0), k -> ConcurrentHashMap.newKeySet());
                long added = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof String[] arr) {
                        for (String item : arr) {
                            if (set.add(item)) added++;
                        }
                    } else if (arg instanceof String s && set.add(s)) {
                        added++;
                    }
                }
                return added;
            });
            lenient().when(setOps.remove(anyString(), any(Object[].class))).thenAnswer(inv -> {
                Set<String> set = sets.get(inv.getArgument(0));
                if (set == null) {
                    return 0L;
                }
                long removed = 0;
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof Object[] arr) {
                        for (Object item : arr) {
                            if (set.remove(item)) removed++;
                        }
                    } else if (set.remove(arg)) {
                        removed++;
                    }
                }
                return removed;
            });
            lenient().when(setOps.members(anyString())).thenAnswer(inv -> {
                Set<String> set = sets.get(inv.getArgument(0));
                return set == null ? Set.of() : Set.copyOf(set);
            });

            lenient().when(template.delete(anyString())).thenAnswer(inv -> {
                String key = inv.getArgument(0);
                boolean removed = values.remove(key) != null;
                removed |= hashes.remove(key) != null;
                removed |= sets.remove(key) != null;
                return removed;
            });
        }

        String dumpAllJson() {
            StringBuilder sb = new StringBuilder();
            values.values().forEach(v -> sb.append(v).append('\n'));
            hashes.values().forEach(m -> m.values().forEach(v -> sb.append(v).append('\n')));
            return sb.toString();
        }
    }
}
