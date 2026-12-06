package com.healthcare.staffing.shared.util;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DecimalMapDeserializer extends ValueDeserializer<Map<String, Object>> {

    @Override
    public Map<String, Object> deserialize(JsonParser parser, DeserializationContext context) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_OBJECT) {
            @SuppressWarnings("unchecked")
            Map<String, Object> unexpected = (Map<String, Object>) context.handleUnexpectedToken(Map.class, parser);
            return unexpected;
        }
        return readObject(parser, context);
    }

    private Map<String, Object> readObject(JsonParser parser, DeserializationContext context) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (String key = parser.nextName(); key != null; key = parser.nextName()) {
            JsonToken valueToken = parser.nextToken();
            if (valueToken == null) {
                context.reportInputMismatch(Map.class, "Unexpected end of input while reading object value for key '%s'", key);
            }
            map.put(key, readValue(parser, valueToken, context));
        }
        if (parser.currentToken() != JsonToken.END_OBJECT) {
            context.reportInputMismatch(Map.class, "Expected END_OBJECT but found %s", parser.currentToken());
        }
        return map;
    }

    private List<Object> readArray(JsonParser parser, DeserializationContext context) {
        List<Object> list = new ArrayList<>();
        while (true) {
            JsonToken token = parser.nextToken();
            if (token == JsonToken.END_ARRAY) {
                return list;
            }
            if (token == null) {
                context.reportInputMismatch(List.class, "Unexpected end of input while reading array");
            }
            list.add(readValue(parser, token, context));
        }
    }

    private Object readValue(JsonParser parser, JsonToken token, DeserializationContext context) {
        return switch (token) {
            case START_OBJECT -> readObject(parser, context);
            case START_ARRAY -> readArray(parser, context);
            case VALUE_STRING -> parser.getString();
            case VALUE_NUMBER_INT -> parser.getNumberValue();
            case VALUE_NUMBER_FLOAT -> {
                try {
                    yield parser.getDecimalValue();
                } catch (NumberFormatException e) {
                    yield context.reportInputMismatch(Number.class, "Non-finite floating point value is not supported");
                }
            }
            case VALUE_TRUE -> Boolean.TRUE;
            case VALUE_FALSE -> Boolean.FALSE;
            case VALUE_NULL -> null;
            case VALUE_EMBEDDED_OBJECT -> parser.getEmbeddedObject();
            default -> context.handleUnexpectedToken(Object.class, parser);
        };
    }
}
