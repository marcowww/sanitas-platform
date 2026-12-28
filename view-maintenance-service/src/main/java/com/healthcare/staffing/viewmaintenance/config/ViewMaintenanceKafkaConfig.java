package com.healthcare.staffing.viewmaintenance.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares both domain event topics with the same partition/replica settings as the write services
 * so topics exist with all partitions before {@code @KafkaListener} containers subscribe, even when
 * {@code view-maintenance-service} boots concurrently with or before the write services (RM-21 / #29).
 */
@Configuration
public class ViewMaintenanceKafkaConfig {

    @Bean
    public NewTopic bookingEventsTopic(
            @Value("${sanitas.kafka.topics.booking-events.partitions:3}") int partitions,
            @Value("${sanitas.kafka.topics.booking-events.replicas:1}") int replicas) {
        return TopicBuilder.name("booking-events")
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }

    @Bean
    public NewTopic carerEventsTopic(
            @Value("${sanitas.kafka.topics.carer-events.partitions:3}") int partitions,
            @Value("${sanitas.kafka.topics.carer-events.replicas:1}") int replicas) {
        return TopicBuilder.name("carer-events")
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }
}
