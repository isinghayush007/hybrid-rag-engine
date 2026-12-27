package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Shared strict JSON parsing helpers for the evaluation data loaders. */
final class StrictJson {

    static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION.mappedFeature())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private StrictJson() {
    }

    static JsonNode parse(String json) throws JsonProcessingException {
        return MAPPER.readTree(json);
    }

    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize evaluation data", error);
        }
    }

    static String writePretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize evaluation data", error);
        }
    }

    static void rejectUnknownFields(
            JsonNode object, Set<String> allowed, Function<String, RuntimeException> failure) {
        var fieldNames = object.fieldNames();
        while (fieldNames.hasNext()) {
            String field = fieldNames.next();
            if (!allowed.contains(field)) {
                throw failure.apply("unknown field '" + field + "'");
            }
        }
    }

    static JsonNode required(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = object.get(field);
        if (value == null) {
            throw failure.apply("missing required field '" + field + "'");
        }
        return value;
    }

    static String requiredText(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = required(object, field, failure);
        if (!value.isTextual()) {
            throw failure.apply("field '" + field + "' must be a string");
        }
        if (value.textValue().isBlank()) {
            throw failure.apply("field '" + field + "' must not be blank");
        }
        return value.textValue();
    }

    static String optionalText(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw failure.apply("field '" + field + "' must be a string or null");
        }
        if (value.textValue().isBlank()) {
            throw failure.apply("field '" + field + "' must not be blank when provided");
        }
        return value.textValue();
    }

    static List<String> requiredTextArray(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = required(object, field, failure);
        if (!value.isArray()) {
            throw failure.apply("field '" + field + "' must be an array of strings");
        }
        return textArray(value, field, failure);
    }

    static List<String> optionalTextArray(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isArray()) {
            throw failure.apply("field '" + field + "' must be an array of strings or null");
        }
        return textArray(value, field, failure);
    }

    private static List<String> textArray(
            JsonNode value, String field, Function<String, RuntimeException> failure) {
        List<String> values = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < value.size(); index++) {
            JsonNode element = value.get(index);
            if (!element.isTextual()) {
                throw failure.apply("field '" + field + "[" + index + "]' must be a string");
            }
            String text = element.textValue();
            if (text.isBlank()) {
                throw failure.apply("field '" + field + "[" + index + "]' must not be blank");
            }
            if (!seen.add(text)) {
                throw failure.apply("field '" + field + "' contains duplicate '" + text + "'");
            }
            values.add(text);
        }
        return List.copyOf(values);
    }

    static boolean requiredBoolean(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = required(object, field, failure);
        if (!value.isBoolean()) {
            throw failure.apply("field '" + field + "' must be a boolean");
        }
        return value.booleanValue();
    }

    static int requiredInt(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = required(object, field, failure);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw failure.apply("field '" + field + "' must be an integer");
        }
        return value.intValue();
    }

    static Integer optionalInt(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw failure.apply("field '" + field + "' must be an integer or null");
        }
        return value.intValue();
    }

    static String rootMessage(Exception error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}