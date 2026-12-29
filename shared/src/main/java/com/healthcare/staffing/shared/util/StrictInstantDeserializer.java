package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * Jackson 3 deserializer for HTTP request {@link Instant} fields (#29 / RM-21).
 * Accepts only ISO-8601 string values that carry {@code Z} or an explicit numeric UTC offset
 * (e.g. {@code 2027-05-01T08:00:00Z} or {@code 2027-05-01T09:00:00+01:00}), rejecting numeric
 * epoch values (such as JavaScript {@code Date.getTime()} milliseconds or integers) and zone-less
 * local date-time strings with HTTP 400.
 */
public class StrictInstantDeserializer extends ValueDeserializer<Instant> {

    @Override
    public Instant deserialize(JsonParser parser, DeserializationContext ctxt) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        String fieldName = parser.currentName();
        String label = (fieldName != null && !fieldName.isBlank()) ? fieldName : "timestamp field";
        if (token != JsonToken.VALUE_STRING) {
            throw new DomainValidationException(
                    label + " must be an ISO-8601 UTC or offset timestamp string (e.g. 2027-05-01T08:00:00Z)");
        }
        String raw = parser.getString();
        if (raw == null || raw.isBlank()) {
            throw new DomainValidationException(
                    label + " must be an ISO-8601 UTC or offset timestamp string (e.g. 2027-05-01T08:00:00Z)");
        }
        try {
            return OffsetDateTime.parse(raw.trim()).toInstant();
        } catch (DateTimeParseException e) {
            throw new DomainValidationException(
                    label + " must be an ISO-8601 UTC or offset timestamp string (e.g. 2027-05-01T08:00:00Z)");
        }
    }
}
