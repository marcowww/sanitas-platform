package com.healthcare.staffing.booking.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BookingKafkaConfigTest {

    @Test
    void declaresBookingEventsTopicWithConfiguredPartitionsAndReplicas() {
        BookingKafkaConfig config = new BookingKafkaConfig();
        NewTopic topic = config.bookingEventsTopic(3, 1);

        assertEquals("booking-events", topic.name());
        assertEquals(3, topic.numPartitions());
        assertEquals(1, topic.replicationFactor());
    }
}
