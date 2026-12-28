package com.healthcare.staffing.viewmaintenance.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
