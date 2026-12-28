package com.healthcare.staffing.carer.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CarerKafkaConfigTest {

    @Test
    void declaresCarerEventsTopicWithConfiguredPartitionsAndReplicas() {
        CarerKafkaConfig config = new CarerKafkaConfig();
        NewTopic topic = config.carerEventsTopic(3, 1);

        assertEquals("carer-events", topic.name());
        assertEquals(3, topic.numPartitions());
        assertEquals(1, topic.replicationFactor());
    }
}
