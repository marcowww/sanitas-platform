package com.healthcare.staffing.shared.logging;

import com.healthcare.staffing.shared.events.booking.BookingCreated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.shared.events.carer.WorkAuthorization;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CorrelationIdsTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void preservesValidCorrelationIdAndRejectsLogInjectionOrOversizedInputs() {
        assertEquals("req-2026_12.abc", CorrelationIds.normalizeOrGenerate("  req-2026_12.abc  "));

        String crlfAttempt = CorrelationIds.normalizeOrGenerate("ok\r\nINFO forged-log-entry");
        assertNotEquals("ok\r\nINFO forged-log-entry", crlfAttempt);
        assertDoesNotThrow(() -> UUID.fromString(crlfAttempt));

        String oversized = CorrelationIds.normalizeOrGenerate("a".repeat(65));
        assertDoesNotThrow(() -> UUID.fromString(oversized));

        String blank = CorrelationIds.normalizeOrGenerate("   ");
        assertDoesNotThrow(() -> UUID.fromString(blank));
    }

    @Test
    void sanitizesDownstreamErrorDetailsWhileRedactingEmailsPhonesAndHtml() {
        assertEquals(
                "Carer has overlapping availability blocks during this time",
                CorrelationIds.sanitizeErrorDetail("Carer has overlapping availability blocks during this time", 500));

        String withPii = "Conflict for nurse.jane@example.test or +44 7700 900123\non shift 11111111-2222-3333-4444-555555555555";
        String sanitized = CorrelationIds.sanitizeErrorDetail(withPii, 409);
        assertFalse(sanitized.contains("nurse.jane@example.test"));
        assertFalse(sanitized.contains("7700"));
        assertFalse(sanitized.contains("\n"));
        assertTrue(sanitized.contains("[REDACTED_EMAIL]"));
        assertTrue(sanitized.contains("[REDACTED_PHONE]"));
        assertTrue(sanitized.contains("11111111-2222-3333-4444-555555555555"));

        assertEquals("HTTP 502", CorrelationIds.sanitizeErrorDetail("<html><body>Bad Gateway</body></html>", 502));
        assertEquals("HTTP 500", CorrelationIds.sanitizeErrorDetail("   ", 500));
    }

    @Test
    void kafkaProducerInterceptorPropagatesMdcCorrelationId() {
        MDC.put(CorrelationIds.MDC_KEY, "corr-kafka-42");
        CorrelationIdKafkaProducerInterceptor interceptor = new CorrelationIdKafkaProducerInterceptor();
        ProducerRecord<String, Object> record = new ProducerRecord<>("carer-events", "key", "payload");

        interceptor.onSend(record);

        var header = record.headers().lastHeader(CorrelationIds.HEADER_NAME);
        assertNotNull(header);
        assertEquals("corr-kafka-42", new String(header.value(), StandardCharsets.UTF_8));
    }

    @Test
    void eventToStringExposesOnlyTypeEventIdAndSchemaVersionNeverPersonalFields() {
        NewCarer carerEvent = new NewCarer(
                UUID.randomUUID(), UUID.randomUUID(), "Jane", "Doe",
                "London", "RN", List.of("BLS"), WorkAuthorization.RESTRICTED, 25, "ACTIVE", 0L, "admin-sub");
        String carerRendered = carerEvent.toString();
        assertEquals("NewCarer[eventId=" + carerEvent.getEventId() + ", v1]", carerRendered);

        BookingCreated bookingEvent = new BookingCreated(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "DAY",
                LocalDateTime.of(2027, 1, 1, 8, 0), LocalDateTime.of(2027, 1, 1, 16, 0),
                "RN", new BigDecimal("35.00"), "Private Ward", "Sensitive notes", List.of("BLS"), 0L, "admin-sub");
        String bookingRendered = bookingEvent.toString();
        assertEquals("BookingCreated[eventId=" + bookingEvent.getEventId() + ", v1]", bookingRendered);
    }
}
