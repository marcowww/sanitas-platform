package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainValidationException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class StrictNumericDeserializersTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    static class SamplePayload {
        @JsonDeserialize(using = StrictBigDecimalDeserializer.class)
        public BigDecimal rate;

        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        public Integer distance;
    }

    @Test
    void acceptsValidJsonNumbersWithExactPrecision() {
        SamplePayload payload = mapper.readValue(
                "{\"rate\": 27.1234567890123456789, \"distance\": 45}", SamplePayload.class);
        assertEquals(new BigDecimal("27.1234567890123456789"), payload.rate);
        assertEquals(45, payload.distance);
    }

    @Test
    void rejectsQuotedNumericStringsAndFractionalIntegers() {
        assertInstanceOf(DomainValidationException.class,
                assertThrows(DatabindException.class,
                        () -> mapper.readValue("{\"rate\": \"27.50\"}", SamplePayload.class)).getCause());
        assertInstanceOf(DomainValidationException.class,
                assertThrows(DatabindException.class,
                        () -> mapper.readValue("{\"rate\": true}", SamplePayload.class)).getCause());
        assertInstanceOf(DomainValidationException.class,
                assertThrows(DatabindException.class,
                        () -> mapper.readValue("{\"distance\": \"45\"}", SamplePayload.class)).getCause());
        assertInstanceOf(DomainValidationException.class,
                assertThrows(DatabindException.class,
                        () -> mapper.readValue("{\"distance\": 45.5}", SamplePayload.class)).getCause());
        assertInstanceOf(DomainValidationException.class,
                assertThrows(DatabindException.class,
                        () -> mapper.readValue("{\"distance\": 9999999999}", SamplePayload.class)).getCause());
    }

    @Test
    void decimalValuesFromExactIntegerHandlesIntegralNumbersAndRejectsInvalidTypes() {
        assertEquals(30, DecimalValues.fromExactInteger(30, "maxTravelDistance"));
        assertEquals(30, DecimalValues.fromExactInteger(30L, "maxTravelDistance"));
        assertEquals(30, DecimalValues.fromExactInteger(new BigDecimal("30.00"), "maxTravelDistance"));
        assertNull(DecimalValues.fromExactInteger(null, "maxTravelDistance"));

        assertThrows(IllegalArgumentException.class,
                () -> DecimalValues.fromExactInteger("30", "maxTravelDistance"));
        assertThrows(IllegalArgumentException.class,
                () -> DecimalValues.fromExactInteger(30.5, "maxTravelDistance"));
    }

    @Test
    void pageResponseValidatesPaginationBounds() {
        assertDoesNotThrow(() -> PageResponse.validatePagination(0, 1));
        assertDoesNotThrow(() -> PageResponse.validatePagination(5, 100));
        assertThrows(DomainValidationException.class, () -> PageResponse.validatePagination(-1, 20));
        assertThrows(DomainValidationException.class, () -> PageResponse.validatePagination(0, 0));
        assertThrows(DomainValidationException.class, () -> PageResponse.validatePagination(0, 101));
    }
}
