package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Strict JSONL golden-set loader.
 *
 * <p>Each non-blank line must be one JSON object with exactly these fields:
 *
 * <ul>
 *   <li>{@code question} (required non-blank string)
 *   <li>{@code goldAnswer} (optional string or null; blank strings are rejected)
 *   <li>{@code goldChunkIds} (required array of unique, non-blank strings; may be empty)
 *   <li>{@code category} (required non-blank string)
 *   <li>{@code answerable} (required boolean)
 * </ul>
 *
 * Unknown fields, duplicate object keys, and trailing tokens are rejected. Blank lines are
 * ignored but still count toward the physical line numbers reported in errors.
 */
public final class GoldenSetLoader {

    private static final Set<String> ALLOWED_FIELDS =
            Set.of("question", "goldAnswer", "goldChunkIds", "category", "answerable");
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION.mappedFeature())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public List<GoldenExample> load(Path path) throws IOException {
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    public List<GoldenExample> parse(String jsonl) {
        if (jsonl == null) {
            throw new IllegalArgumentException("jsonl must not be null");
        }
        List<GoldenExample> examples = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(jsonl))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (lineNumber == 1 && line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                if (line.isBlank()) {
                    continue;
                }
                examples.add(parseLine(line, lineNumber));
            }
        } catch (IOException impossible) {
            throw new IllegalStateException("Reading an in-memory string failed", impossible);
        }
        return List.copyOf(examples);
    }

    private GoldenExample parseLine(String line, int lineNumber) {
        JsonNode object;
        try {
            object = MAPPER.readTree(line);
        } catch (Exception error) {
            throw failure(lineNumber, "invalid JSON: " + rootMessage(error));
        }
        if (object == null || !object.isObject()) {
            throw failure(lineNumber, "expected a JSON object");
        }
        var fieldNames = object.fieldNames();
        while (fieldNames.hasNext()) {
            String field = fieldNames.next();
            if (!ALLOWED_FIELDS.contains(field)) {
                throw failure(lineNumber, "unknown field '" + field + "'");
            }
        }
        String question = requiredText(object, "question", lineNumber);
        String goldAnswer = optionalText(object, "goldAnswer", lineNumber);
        List<String> goldChunkIds = requiredTextArray(object, "goldChunkIds", lineNumber);
        String category = requiredText(object, "category", lineNumber);
        boolean answerable = requiredBoolean(object, "answerable", lineNumber);
        return new GoldenExample(question, goldAnswer, goldChunkIds, category, answerable);
    }

    private static String requiredText(JsonNode object, String field, int lineNumber) {
        JsonNode value = required(object, field, lineNumber);
        if (!value.isTextual()) {
            throw failure(lineNumber, "field '" + field + "' must be a string");
        }
        if (value.textValue().isBlank()) {
            throw failure(lineNumber, "field '" + field + "' must not be blank");
        }
        return value.textValue();
    }

    private static String optionalText(JsonNode object, String field, int lineNumber) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw failure(lineNumber, "field '" + field + "' must be a string or null");
        }
        if (value.textValue().isBlank()) {
            throw failure(lineNumber, "field '" + field + "' must not be blank when provided");
        }
        return value.textValue();
    }

    private static List<String> requiredTextArray(JsonNode object, String field, int lineNumber) {
        JsonNode value = required(object, field, lineNumber);
        if (!value.isArray()) {
            throw failure(lineNumber, "field '" + field + "' must be an array of strings");
        }
        List<String> values = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < value.size(); index++) {
            JsonNode element = value.get(index);
            if (!element.isTextual()) {
                throw failure(lineNumber, "field '" + field + "[" + index + "]' must be a string");
            }
            String text = element.textValue();
            if (text.isBlank()) {
                throw failure(
                        lineNumber, "field '" + field + "[" + index + "]' must not be blank");
            }
            if (!seen.add(text)) {
                throw failure(lineNumber, "field '" + field + "' contains duplicate '" + text + "'");
            }
            values.add(text);
        }
        return List.copyOf(values);
    }

    private static boolean requiredBoolean(JsonNode object, String field, int lineNumber) {
        JsonNode value = required(object, field, lineNumber);
        if (!value.isBoolean()) {
            throw failure(lineNumber, "field '" + field + "' must be a boolean");
        }
        return value.booleanValue();
    }

    private static JsonNode required(JsonNode object, String field, int lineNumber) {
        JsonNode value = object.get(field);
        if (value == null) {
            throw failure(lineNumber, "missing required field '" + field + "'");
        }
        return value;
    }

    private static String rootMessage(Exception error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }

    private static GoldenSetParseException failure(int lineNumber, String message) {
        return new GoldenSetParseException(lineNumber, message);
    }
}