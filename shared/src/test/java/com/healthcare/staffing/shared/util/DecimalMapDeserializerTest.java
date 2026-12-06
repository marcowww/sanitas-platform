package com.healthcare.staffing.shared.util;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DecimalMapDeserializerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    static class Wrapper {
        @JsonDeserialize(using = DecimalMapDeserializer.class)
        public Map<String, Object> data;
    }

    @Test
    void preservesHighPrecisionDecimalsNestedStructuresAndNulls() {
        String json = """
                {
                  "data": {
                    "hourlyRate": {"old": 25.00, "new": 27.1234567890123456789},
                    "count": 42,
                    "bigInt": 999999999999999999999999999999,
                    "active": true,
                    "disabled": false,
                    "notes": null,
                    "tags": ["BLS", 12.34567890123456789, null]
                  }
                }
                """;

        Wrapper wrapper = mapper.readValue(json, Wrapper.class);
        assertNotNull(wrapper.data);

        @SuppressWarnings("unchecked")
        Map<String, Object> rate = (Map<String, Object>) wrapper.data.get("hourlyRate");
        assertEquals(new BigDecimal("25.00"), rate.get("old"));
        assertEquals(new BigDecimal("27.1234567890123456789"), rate.get("new"));
        assertEquals(42, wrapper.data.get("count"));
        assertEquals(new BigInteger("999999999999999999999999999999"), wrapper.data.get("bigInt"));
        assertEquals(Boolean.TRUE, wrapper.data.get("active"));
        assertEquals(Boolean.FALSE, wrapper.data.get("disabled"));
        assertTrue(wrapper.data.containsKey("notes"));
        assertNull(wrapper.data.get("notes"));

        @SuppressWarnings("unchecked")
        List<Object> tags = (List<Object>) wrapper.data.get("tags");
        assertEquals(List.of("BLS", new BigDecimal("12.34567890123456789")), tags.subList(0, 2));
        assertNull(tags.get(2));
    }

    @Test
    void handlesNullMapAndConvertValue() {
        Wrapper nullWrapper = mapper.readValue("{\"data\": null}", Wrapper.class);
        assertNull(nullWrapper.data);

        Wrapper converted = mapper.convertValue(Map.of("data", Map.of("hourlyRate", new BigDecimal("35.50"))), Wrapper.class);
        assertEquals(new BigDecimal("35.50"), converted.data.get("hourlyRate"));
    }

    @Test
    void rejectsNonObjectRootAndTruncatedInputWithJacksonException() {
        assertThrows(JacksonException.class, () -> mapper.readValue("{\"data\": [1, 2]}", Wrapper.class));
        assertThrows(JacksonException.class, () -> mapper.readValue("{\"data\": {\"a\": ", Wrapper.class));
        assertThrows(JacksonException.class, () -> mapper.readValue("{\"data\": {\"arr\": [1, ", Wrapper.class));
    }
}
