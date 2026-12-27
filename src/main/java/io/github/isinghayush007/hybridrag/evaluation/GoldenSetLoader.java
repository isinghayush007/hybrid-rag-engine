package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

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
        Function<String, RuntimeException> failure = message -> failure(lineNumber, message);
        JsonNode object;
        try {
            object = StrictJson.parse(line);
        } catch (Exception error) {
            throw failure(lineNumber, "invalid JSON: " + StrictJson.rootMessage(error));
        }
        if (object == null || !object.isObject()) {
            throw failure.apply("expected a JSON object");
        }
        StrictJson.rejectUnknownFields(object, ALLOWED_FIELDS, failure);
        String question = StrictJson.requiredText(object, "question", failure);
        String goldAnswer = StrictJson.optionalText(object, "goldAnswer", failure);
        List<String> goldChunkIds = StrictJson.requiredTextArray(object, "goldChunkIds", failure);
        String category = StrictJson.requiredText(object, "category", failure);
        boolean answerable = StrictJson.requiredBoolean(object, "answerable", failure);
        return new GoldenExample(question, goldAnswer, goldChunkIds, category, answerable);
    }

    private static GoldenSetParseException failure(int lineNumber, String message) {
        return new GoldenSetParseException(lineNumber, message);
    }
}