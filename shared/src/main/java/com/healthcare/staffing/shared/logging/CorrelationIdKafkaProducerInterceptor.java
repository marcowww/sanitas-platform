package com.healthcare.staffing.shared.logging;

import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Kafka producer interceptor propagating the active SLF4J MDC correlation ID
 * (or generating a fresh safe UUID) onto outbound domain event record headers.
 */
public class CorrelationIdKafkaProducerInterceptor implements ProducerInterceptor<String, Object> {

    @Override
    public ProducerRecord<String, Object> onSend(ProducerRecord<String, Object> record) {
        if (record.headers().lastHeader(CorrelationIds.HEADER_NAME) == null) {
            String correlationId = CorrelationIds.currentOrGenerate();
            record.headers().add(
                    CorrelationIds.HEADER_NAME,
                    correlationId.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Override
    public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
        // no-op
    }

    @Override
    public void close() {
        // no-op
    }

    @Override
    public void configure(Map<String, ?> configs) {
        // no-op
    }
}
