package com.healthcare.staffing.viewmaintenance.config;

import com.healthcare.staffing.shared.events.booking.BookingBooked;
import com.healthcare.staffing.shared.events.booking.BookingCancelled;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.BookingCompleted;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.booking.BookingEvent;
import com.healthcare.staffing.shared.events.booking.BookingModified;
import com.healthcare.staffing.shared.events.booking.BookingOpenToCarersChanged;
import com.healthcare.staffing.shared.events.booking.BookingPullout;
import org.apache.kafka.clients.admin.NewTopic;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ViewMaintenanceKafkaConfigTest {

    @Test
    void declaresBothDomainTopicsWithConfiguredPartitionsAndReplicas() {
        ViewMaintenanceKafkaConfig config = new ViewMaintenanceKafkaConfig();
        NewTopic bookingTopic = config.bookingEventsTopic(3, 1);
        NewTopic carerTopic = config.carerEventsTopic(3, 1);

        assertEquals("booking-events", bookingTopic.name());
        assertEquals(3, bookingTopic.numPartitions());
        assertEquals(1, bookingTopic.replicationFactor());

        assertEquals("carer-events", carerTopic.name());
        assertEquals(3, carerTopic.numPartitions());
        assertEquals(1, carerTopic.replicationFactor());
    }

    @Test
    void consumerTypeMappingDeserializesAllBookingEventTypesIncludingOpenToCarersChanged() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties props = yaml.getObject();
        assertNotNull(props);

        String consumerTypeMapping = props.getProperty("spring.kafka.consumer.properties.spring.json.type.mapping");
        String trustedPackages = props.getProperty("spring.kafka.consumer.properties.spring.json.trusted.packages");
        assertNotNull(consumerTypeMapping);
        assertNotNull(trustedPackages);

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
        changes.setHourlyRate(new BigDecimal("38.00"));

        List<BookingEvent> events = List.of(
                new BookingCreated(
                        bookingId, orgId, facilityId, "DAY",
                        Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                        "RN", new BigDecimal("35.00"), "London", null, List.of("BLS"), 0L, "fm-sub-1"),
                new BookingModified(bookingId, changes, "Rate update", 1L, "fm-sub-1"),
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
