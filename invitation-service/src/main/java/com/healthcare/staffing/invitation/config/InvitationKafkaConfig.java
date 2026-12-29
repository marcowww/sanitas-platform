package com.healthcare.staffing.invitation.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class InvitationKafkaConfig {

    @Bean
    public NewTopic invitationEventsTopic(
            @Value("${sanitas.kafka.topics.invitation-events.partitions:3}") int partitions,
            @Value("${sanitas.kafka.topics.invitation-events.replicas:1}") int replicas) {
        return TopicBuilder.name("invitation-events")
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }

    @Bean
    public NewTopic bookingEventsTopic(
            @Value("${sanitas.kafka.topics.booking-events.partitions:3}") int partitions,
            @Value("${sanitas.kafka.topics.booking-events.replicas:1}") int replicas) {
        return TopicBuilder.name("booking-events")
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }
}
