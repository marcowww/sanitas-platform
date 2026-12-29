package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.dto.EligibleShiftDto;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.events.booking.BookingChanges;
import com.healthcare.staffing.shared.events.booking.BookingCreated;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StrictInstantDeserializerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private static class StrictHolder {
        @JsonDeserialize(using = StrictInstantDeserializer.class)
        public Instant startTime;
    }

    @Test
    void strictDeserializerAcceptsUtcAndOffsetStringsOnly() {
        StrictHolder utc = mapper.readValue("{\"startTime\":\"2027-05-01T08:00:00Z\"}", StrictHolder.class);
        assertEquals(Instant.parse("2027-05-01T08:00:00Z"), utc.startTime);

        StrictHolder bst = mapper.readValue("{\"startTime\":\"2027-05-01T09:00:00+01:00\"}", StrictHolder.class);
        assertEquals(Instant.parse("2027-05-01T08:00:00Z"), bst.startTime);

        StrictHolder nullValue = mapper.readValue("{\"startTime\":null}", StrictHolder.class);
        assertNull(nullValue.startTime);
    }

    @Test
    void strictDeserializerRejectsNumericEpochsAndZonelessStrings() {
        String[] invalidPayloads = {
                "{\"startTime\":1777622400000}",
                "{\"startTime\":1}",
                "{\"startTime\":1777622400.5}",
                "{\"startTime\":\"2027-05-01T08:00:00\"}",
                "{\"startTime\":\"\"}",
                "{\"startTime\":true}"
        };
        for (String json : invalidPayloads) {
            Exception ex = assertThrows(tools.jackson.databind.DatabindException.class,
                    () -> mapper.readValue(json, StrictHolder.class),
                    "Expected rejection for payload: " + json);
            assertInstanceOf(DomainValidationException.class, ex.getCause());
        }
    }

    @Test
    void lenientDeserializerReadsLegacyZonelessKafkaAndRedisPayloadsAsUtc() {
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facId = UUID.randomUUID();

        String legacyCreatedJson = """
                {
                  "eventId": "%s",
                  "schemaVersion": 1,
                  "occurredAt": "2027-05-01T07:00:00Z",
                  "aggregateVersion": 0,
                  "actorId": "admin-1",
                  "bookingId": "%s",
                  "organisationId": "%s",
                  "facilityId": "%s",
                  "shift": "DAY",
                  "startTime": "2027-07-01T08:00:00",
                  "endTime": "2027-07-01T16:00:00",
                  "grade": "RN",
                  "hourlyRate": 35.00,
                  "location": "London",
                  "requiredQualifications": ["BLS"]
                }
                """.formatted(UUID.randomUUID(), id, orgId, facId);
        BookingCreated created = mapper.readValue(legacyCreatedJson, BookingCreated.class);
        assertEquals(Instant.parse("2027-07-01T08:00:00Z"), created.getStartTime());
        assertEquals(Instant.parse("2027-07-01T16:00:00Z"), created.getEndTime());

        String legacyChangesJson = """
                {
                  "startTime": "2027-07-01T09:00:00",
                  "endTime": "2027-07-01T17:00:00Z"
                }
                """;
        BookingChanges changes = mapper.readValue(legacyChangesJson, BookingChanges.class);
        assertEquals(Instant.parse("2027-07-01T09:00:00Z"), changes.getStartTime());
        assertEquals(Instant.parse("2027-07-01T17:00:00Z"), changes.getEndTime());

        String legacyShiftDtoJson = """
                {
                  "bookingId": "%s",
                  "organisationId": "%s",
                  "facilityId": "%s",
                  "shift": "DAY",
                  "startTime": "2027-07-01T08:00:00",
                  "endTime": "2027-07-01T16:00:00",
                  "grade": "RN",
                  "hourlyRate": 35.00,
                  "location": "London",
                  "status": "OPEN"
                }
                """.formatted(id, orgId, facId);
        EligibleShiftDto dto = mapper.readValue(legacyShiftDtoJson, EligibleShiftDto.class);
        assertEquals(Instant.parse("2027-07-01T08:00:00Z"), dto.getStartTime());
        assertEquals(Instant.parse("2027-07-01T16:00:00Z"), dto.getEndTime());

        // Numeric epoch values are still rejected even in lenient mode
        Exception numericEx = assertThrows(tools.jackson.databind.DatabindException.class,
                () -> mapper.readValue("{\"startTime\":1777622400000}", BookingChanges.class));
        assertInstanceOf(DomainValidationException.class, numericEx.getCause());
    }
}
