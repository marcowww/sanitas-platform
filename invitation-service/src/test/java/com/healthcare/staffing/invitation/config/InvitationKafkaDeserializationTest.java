package com.healthcare.staffing.invitation.config;

import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingEvent;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that {@code invitation-service}'s Kafka consumer {@code spring.json.type.mapping}
 * in {@code application.yml} maps and deserializes every event type published on {@code booking-events},
 * preventing poison-pill stalls when non-invitation-triggering events arrive on the topic.
 */
class InvitationKafkaDeserializationTest {

    @Test
    void consumerTypeMappingDeserializesAllSixBookingEventTypes() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties props = yaml.getObject();
        assertNotNull(props);

        String consumerTypeMapping = props.getProperty("spring.kafka.consumer.properties.spring.json.type.mapping");
        String trustedPackages = props.getProperty("spring.kafka.consumer.properties.spring.json.trusted.packages");
        assertNotNull(consumerTypeMapping, "Consumer type mapping must be configured in application.yml");
        assertNotNull(trustedPackages, "Consumer trusted packages must be configured in application.yml");

        Map<String, Object> serializerConfigs = new HashMap<>();
        serializerConfigs.put("spring.json.type.mapping", consumerTypeMapping);

        Map<String, Object> deserializerConfigs = new HashMap<>();
        deserializerConfigs.put("spring.json.trusted.packages", trustedPackages);
        deserializerConfigs.put("spring.json.type.mapping", consumerTypeMapping);

        UUID bookingId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        BookingChanges changes = new BookingChanges();
        changes.setHourlyRate(new BigDecimal("32.00"));

        List<BookingEvent> events = List.of(
                new BookingCreated(
                        bookingId, orgId, facilityId, "DAY",
                        Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "fm-sub-1"),
                new BookingModified(bookingId, changes, "Rate adjustment", 1L, "fm-sub-1"),
                new BookingBooked(bookingId, carerId, 2L, "carer-sub-1"),
                new BookingPullout(bookingId, carerId, "Emergency", 3L, "carer-sub-1"),
                new BookingCancelled(bookingId, "Ward closed", carerId, 4L, "fm-sub-1"),
                new BookingCompleted(bookingId, carerId, 5L, "fm-sub-1"),
                new BookingOpenToCarersChanged(bookingId, false, 6L, "SYSTEM:booking-service")
        );

        try (JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>();
             JacksonJsonDeserializer<Object> deserializer = new JacksonJsonDeserializer<>()) {
            serializer.configure(serializerConfigs, false);
            deserializer.configure(deserializerConfigs, false);

            for (BookingEvent event : events) {
                RecordHeaders headers = new RecordHeaders();
                byte[] payload = serializer.serialize("booking-events", headers, event);
                assertNotNull(payload);

                Object deserialized = deserializer.deserialize("booking-events", headers, payload);
                assertNotNull(deserialized, "Failed to deserialize " + event.getClass().getSimpleName());
                assertEquals(event.getClass(), deserialized.getClass());
                assertEquals(bookingId, ((BookingEvent) deserialized).getBookingId());
            }
        }
    }
}
