package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Strict JSON loader for {@link GoldenSetManifest}. */
public final class GoldenSetManifestLoader {

    private static final Set<String> MANIFEST_FIELDS =
            Set.of("datasetVersion", "corpusManifestSha256", "questionCount", "heading", "fixed");
    private static final Set<String> PROJECTION_FIELDS = Set.of(
            "file", "sha256", "parserVersion", "chunkingStrategy", "maxTokens", "overlapTokens",
            "indexConfigHash", "configSha256", "chunkCount");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    public GoldenSetManifest load(Path path) throws IOException {
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    public GoldenSetManifest parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        Function<String, RuntimeException> failure = GoldenSetManifestLoader::manifestFailure;
        JsonNode root;
        try {
            root = StrictJson.parse(json);
        } catch (Exception error) {
            throw manifestFailure("invalid JSON: " + StrictJson.rootMessage(error));
        }
        if (root == null || !root.isObject()) {
            throw manifestFailure("expected a JSON object");
        }
        StrictJson.rejectUnknownFields(root, MANIFEST_FIELDS, failure);
        String datasetVersion = StrictJson.requiredText(root, "datasetVersion", failure);
        String corpusManifestSha256 = sha256(root, "corpusManifestSha256", failure);
        int questionCount = StrictJson.requiredInt(root, "questionCount", failure);
        if (questionCount < 0) {
            throw failure.apply("field 'questionCount' must not be negative");
        }
        GoldenSetManifest.Projection heading =
                projection(StrictJson.required(root, "heading", failure), "heading");
        GoldenSetManifest.Projection fixed =
                projection(StrictJson.required(root, "fixed", failure), "fixed");
        return new GoldenSetManifest(datasetVersion, corpusManifestSha256, questionCount, heading, fixed);
    }

    private static GoldenSetManifest.Projection projection(JsonNode value, String name) {
        String location = "golden-set manifest " + name;
        Function<String, RuntimeException> failure =
                message -> new GoldenSetManifestException(location + ": " + message);
        if (!value.isObject()) {
            throw failure.apply("expected a JSON object");
        }
        StrictJson.rejectUnknownFields(value, PROJECTION_FIELDS, failure);
        String file = CorpusPaths.requireSafeRelativeFile(
                StrictJson.requiredText(value, "file", failure), failure);
        String sha256 = sha256(value, "sha256", failure);
        String parserVersion = StrictJson.requiredText(value, "parserVersion", failure);
        String chunkingStrategy = StrictJson.requiredText(value, "chunkingStrategy", failure);
        int maxTokens = StrictJson.requiredInt(value, "maxTokens", failure);
        int overlapTokens = StrictJson.requiredInt(value, "overlapTokens", failure);
        if (maxTokens < 1) {
            throw failure.apply("field 'maxTokens' must be positive");
        }
        if (overlapTokens < 0 || overlapTokens >= maxTokens) {
            throw failure.apply("field 'overlapTokens' must be between 0 and maxTokens");
        }
        String indexConfigHash = StrictJson.requiredText(value, "indexConfigHash", failure);
        String configSha256 = sha256(value, "configSha256", failure);
        int chunkCount = StrictJson.requiredInt(value, "chunkCount", failure);
        if (chunkCount < 0) {
            throw failure.apply("field 'chunkCount' must not be negative");
        }
        return new GoldenSetManifest.Projection(
                file,
                sha256,
                parserVersion,
                chunkingStrategy,
                maxTokens,
                overlapTokens,
                indexConfigHash,
                configSha256,
                chunkCount);
    }

    private static String sha256(
            JsonNode object, String field, Function<String, RuntimeException> failure) {
        String value = StrictJson.requiredText(object, field, failure);
        if (!SHA256.matcher(value).matches()) {
            throw failure.apply("field '" + field + "' must be 64 hexadecimal characters");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static GoldenSetManifestException manifestFailure(String message) {
        return new GoldenSetManifestException("golden-set manifest: " + message);
    }
}