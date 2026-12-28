package com.healthcare.staffing.carer.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class CarerKafkaConfig {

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
