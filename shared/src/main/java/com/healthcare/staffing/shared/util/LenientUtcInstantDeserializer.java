package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

/**
 * Jackson 3 deserializer for internal Kafka events and Redis projections (#29 / RM-21).
 * Parses ISO-8601 UTC/offset strings via {@link OffsetDateTime}, and falls back to interpreting
 * legacy pre-migration zone-less {@link LocalDateTime} strings as UTC (matching the PostgreSQL
 * {@code AT TIME ZONE 'UTC'} migration) so retained Kafka topics and cached Redis entries remain
 * readable across upgrades. Still rejects numeric epoch values and malformed strings.
 */
public class LenientUtcInstantDeserializer extends ValueDeserializer<Instant> {

    @Override
    public Instant deserialize(JsonParser parser, DeserializationContext ctxt) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        String fieldName = parser.currentName();
        String label = (fieldName != null && !fieldName.isBlank()) ? fieldName : "timestamp field";
        if (token != JsonToken.VALUE_STRING) {
            throw new DomainValidationException(label + " must be an ISO-8601 timestamp string");
        }
        String raw = parser.getString();
        if (raw == null || raw.isBlank()) {
            throw new DomainValidationException(label + " must be an ISO-8601 timestamp string");
        }
        String trimmed = raw.trim();
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC);
            } catch (DateTimeParseException e) {
                throw new DomainValidationException(label + " must be a valid ISO-8601 timestamp string");
            }
        }
    }
}
