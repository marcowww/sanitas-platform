package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.math.BigDecimal;

/**
 * Jackson 3 deserializer that accepts only JSON numeric tokens (int/float) as exact
 * {@link BigDecimal} values, rejecting quoted strings, booleans, and non-numeric tokens.
 */
public class StrictBigDecimalDeserializer extends ValueDeserializer<BigDecimal> {

    @Override
    public BigDecimal deserialize(JsonParser parser, DeserializationContext ctxt) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.VALUE_NUMBER_INT || token == JsonToken.VALUE_NUMBER_FLOAT) {
            BigDecimal value = parser.getDecimalValue();
            if (value.scale() > 2) {
                BigDecimal stripped = value.stripTrailingZeros();
                if (stripped.scale() < 0) {
                    stripped = stripped.setScale(0);
                }
                return stripped;
            }
            return value;
        }
        String fieldName = parser.currentName();
        String label = (fieldName != null && !fieldName.isBlank()) ? fieldName : "numeric field";
        throw new DomainValidationException(label + " must be a JSON number");
    }
}
