package com.healthcare.staffing.viewmaintenance;

import com.healthcare.staffing.shared.events.carer.CarerDeleted;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewPartitions;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies F1: when a 1-partition topic is expanded to 3 partitions while a consumer group is active,
 * {@code auto.offset.reset=earliest} ensures records published to newly added partitions (e.g. partition 2)
 * are delivered from offset 0 rather than silently skipped.
 */
@SpringJUnitConfig
@EmbeddedKafka(partitions = 1, topics = {"carer-events-expand-test"})
class PartitionExpansionDeliveryIntegrationTest {

    private static final String TOPIC = "carer-events-expand-test";
    private static final String TYPE_MAPPING =
            "CarerDeleted:com.healthcare.staffing.shared.events.carer.CarerDeleted";

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Test
    void consumerWithEarliestOffsetResetReceivesEventsPublishedToNewlyExpandedPartition() throws Exception {
        String brokers = embeddedKafka.getBrokersAsString();
        UUID carerId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        CarerDeleted expected = new CarerDeleted(carerId, orgId, 2L, "admin-sub-1");

        Map<String, Object> consumerProps = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers,
                ConsumerConfig.GROUP_ID_CONFIG, "expand-test-group-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.METADATA_MAX_AGE_CONFIG, "250",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JacksonJsonDeserializer.class,
                "spring.json.type.mapping", TYPE_MAPPING,
                "spring.json.trusted.packages", "com.healthcare.staffing.shared.events,com.healthcare.staffing.shared.events.carer"
        );

        Map<String, Object> producerProps = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class,
                "spring.json.type.mapping", TYPE_MAPPING
        );

        try (KafkaConsumer<String, Object> consumer = new KafkaConsumer<>(consumerProps);
             KafkaProducer<String, Object> producer = new KafkaProducer<>(producerProps);
             AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers))) {

            // Subscribe while topic still has 1 partition and establish group assignment on partition 0
            consumer.subscribe(List.of(TOPIC));
            long assignDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (consumer.assignment().isEmpty() && System.nanoTime() < assignDeadline) {
                consumer.poll(Duration.ofMillis(100));
            }
            assertEquals(1, consumer.assignment().size(), "Consumer should start with only partition 0 assigned");

            // Expand topic from 1 -> 3 partitions while consumer is running
            admin.createPartitions(Map.of(TOPIC, NewPartitions.increaseTo(3)))
                    .all()
                    .get(10, TimeUnit.SECONDS);

            // Publish CarerDeleted directly to newly created partition 2 BEFORE consumer refreshes metadata
            producer.send(new ProducerRecord<>(TOPIC, 2, carerId.toString(), expected))
                    .get(10, TimeUnit.SECONDS);

            // Consumer must discover partition 2 and read offset 0 (not skip it via 'latest')
            ConsumerRecord<String, Object> received = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (received == null && System.nanoTime() < deadline) {
                ConsumerRecords<String, Object> records = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, Object> record : records) {
                    if (record.partition() == 2 && carerId.toString().equals(record.key())) {
                        received = record;
                        break;
                    }
                }
            }

            assertNotNull(received, "Record published to newly expanded partition 2 must not be skipped");
            CarerDeleted deserialized = assertInstanceOf(CarerDeleted.class, received.value());
            assertEquals(carerId, deserialized.getCarerId());
            assertEquals(orgId, deserialized.getOrganisationId());
            assertEquals(2L, deserialized.getAggregateVersion());
        }
    }
}
