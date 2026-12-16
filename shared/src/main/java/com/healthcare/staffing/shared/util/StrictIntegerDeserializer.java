package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.math.BigInteger;

/**
 * Jackson 3 deserializer that accepts only JSON integer tokens within 32-bit {@link Integer}
 * range, rejecting quoted strings, floating-point numbers, booleans, and overflows.
 */
public class StrictIntegerDeserializer extends ValueDeserializer<Integer> {

    private static final BigInteger MIN_INT = BigInteger.valueOf(Integer.MIN_VALUE);
    private static final BigInteger MAX_INT = BigInteger.valueOf(Integer.MAX_VALUE);

    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext ctxt) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        String fieldName = parser.currentName();
        String label = (fieldName != null && !fieldName.isBlank()) ? fieldName : "integer field";
        if (token == JsonToken.VALUE_NUMBER_INT) {
            BigInteger value = parser.getBigIntegerValue();
            if (value.compareTo(MIN_INT) < 0 || value.compareTo(MAX_INT) > 0) {
                throw new DomainValidationException(label + " is out of integer range");
            }
            return value.intValueExact();
        }
        throw new DomainValidationException(label + " must be a JSON integer");
    }
}
