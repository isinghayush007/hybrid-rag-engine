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
 * Strict JSONL loader for authored golden seeds.
 *
 * <p>The five logical golden fields are accepted exactly as in {@link GoldenSetLoader}; the
 * additional {@code evidenceAnchors} array carries source URI, optional heading path/page, exact
 * evidence text, and the expected source match count.
 */
public final class GoldenSeedLoader {

    private static final Set<String> ALLOWED_FIELDS = Set.of(
            "question", "goldAnswer", "goldChunkIds", "category", "answerable", "evidenceAnchors");
    private static final Set<String> ANCHOR_FIELDS =
            Set.of("sourceUri", "headingPath", "page", "evidenceText", "expectedMatchCount");

    public List<GoldenSeed> load(Path path) throws IOException {
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    public List<GoldenSeed> parse(String jsonl) {
        if (jsonl == null) {
            throw new IllegalArgumentException("jsonl must not be null");
        }
        List<GoldenSeed> seeds = new ArrayList<>();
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
                seeds.add(parseLine(line, lineNumber));
            }
        } catch (IOException impossible) {
            throw new IllegalStateException("Reading an in-memory string failed", impossible);
        }
        return List.copyOf(seeds);
    }

    private GoldenSeed parseLine(String line, int lineNumber) {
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
        List<GoldenSeed.EvidenceAnchor> anchors =
                parseAnchors(StrictJson.required(object, "evidenceAnchors", failure), failure);
        return new GoldenSeed(question, goldAnswer, goldChunkIds, category, answerable, anchors);
    }

    private static List<GoldenSeed.EvidenceAnchor> parseAnchors(
            JsonNode value, Function<String, RuntimeException> failure) {
        if (!value.isArray()) {
            throw failure.apply("field 'evidenceAnchors' must be an array");
        }
        List<GoldenSeed.EvidenceAnchor> anchors = new ArrayList<>();
        for (int index = 0; index < value.size(); index++) {
            int anchorIndex = index;
            Function<String, RuntimeException> anchorFailure =
                    message -> failure.apply("evidenceAnchors[" + anchorIndex + "]: " + message);
            JsonNode anchor = value.get(index);
            if (!anchor.isObject()) {
                throw anchorFailure.apply("expected a JSON object");
            }
            StrictJson.rejectUnknownFields(anchor, ANCHOR_FIELDS, anchorFailure);
            String sourceUri = StrictJson.requiredText(anchor, "sourceUri", anchorFailure);
            List<String> headingPath =
                    StrictJson.optionalTextArray(anchor, "headingPath", anchorFailure);
            Integer page = StrictJson.optionalInt(anchor, "page", anchorFailure);
            String evidenceText = StrictJson.requiredText(anchor, "evidenceText", anchorFailure);
            int expectedMatchCount =
                    StrictJson.requiredInt(anchor, "expectedMatchCount", anchorFailure);
            if (page != null && page < 1) {
                throw anchorFailure.apply("field 'page' must be positive");
            }
            if (expectedMatchCount < 1) {
                throw anchorFailure.apply("field 'expectedMatchCount' must be positive");
            }
            anchors.add(new GoldenSeed.EvidenceAnchor(
                    sourceUri, headingPath, page, evidenceText, expectedMatchCount));
        }
        return List.copyOf(anchors);
    }

    private static GoldenSetParseException failure(int lineNumber, String message) {
        return new GoldenSetParseException(lineNumber, message);
    }
}