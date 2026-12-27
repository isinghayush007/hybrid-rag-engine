package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Strict JSON loader and validator for {@link CorpusManifest}.
 *
 * <p>Full mode enforces the design's 200-500 page corpus size. Small mode is for tests and skips
 * only that size range; required fields, uniqueness, safe local paths, dates, URLs, and checksums
 * are always validated.
 */
public final class CorpusManifestLoader {

    private static final Set<String> MANIFEST_FIELDS = Set.of("datasetVersion", "sources");
    private static final Set<String> SOURCE_FIELDS = Set.of(
            "product", "productVersion", "sourceUrls", "retrievalDate", "license", "reuseTerms",
            "pages");
    private static final Set<String> PAGE_FIELDS = Set.of("url", "file", "sha256");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final int MIN_FULL_PAGES = 200;
    private static final int MAX_FULL_PAGES = 500;

    public CorpusManifest load(Path path) throws IOException {
        return load(path, ValidationMode.FULL);
    }

    public CorpusManifest load(Path path, ValidationMode mode) throws IOException {
        return parse(Files.readString(path, StandardCharsets.UTF_8), mode);
    }

    public CorpusManifest parse(String json) {
        return parse(json, ValidationMode.FULL);
    }

    public CorpusManifest parse(String json, ValidationMode mode) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        Function<String, RuntimeException> failure = CorpusManifestLoader::manifestFailure;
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
        List<CorpusManifest.Source> sources = parseSources(
                StrictJson.required(root, "sources", failure), mode);
        CorpusManifest manifest = new CorpusManifest(datasetVersion, sources);
        if (mode == ValidationMode.FULL) {
            int pages = manifest.pageCount();
            if (pages < MIN_FULL_PAGES || pages > MAX_FULL_PAGES) {
                throw manifestFailure(
                        "full corpus must contain " + MIN_FULL_PAGES + "-" + MAX_FULL_PAGES
                                + " pages but contains " + pages);
            }
        }
        return manifest;
    }

    private static List<CorpusManifest.Source> parseSources(JsonNode value, ValidationMode mode) {
        if (!value.isArray()) {
            throw manifestFailure("field 'sources' must be an array");
        }
        if (value.isEmpty()) {
            throw manifestFailure("field 'sources' must not be empty");
        }
        List<CorpusManifest.Source> sources = new ArrayList<>();
        Set<String> sourceKeys = new HashSet<>();
        Set<String> pageUrls = new HashSet<>();
        Set<String> pageFiles = new HashSet<>();
        for (int sourceIndex = 0; sourceIndex < value.size(); sourceIndex++) {
            String location = "sources[" + sourceIndex + "]";
            Function<String, RuntimeException> failure = message -> failure(location, message);
            JsonNode source = value.get(sourceIndex);
            if (!source.isObject()) {
                throw failure.apply("expected a JSON object");
            }
            StrictJson.rejectUnknownFields(source, SOURCE_FIELDS, failure);
            String product = StrictJson.requiredText(source, "product", failure);
            String productVersion = StrictJson.requiredText(source, "productVersion", failure);
            List<String> sourceUrls = parseSourceUrls(source, failure);
            LocalDate retrievalDate = parseRetrievalDate(source, failure);
            String license = StrictJson.requiredText(source, "license", failure);
            String reuseTerms = StrictJson.requiredText(source, "reuseTerms", failure);
            List<CorpusManifest.Page> pages = parsePages(
                    StrictJson.required(source, "pages", failure),
                    location,
                    pageUrls,
                    pageFiles);
            String sourceKey = product + "@" + productVersion;
            if (!sourceKeys.add(sourceKey)) {
                throw failure.apply("duplicate source '" + sourceKey + "'");
            }
            sources.add(new CorpusManifest.Source(
                    product, productVersion, sourceUrls, retrievalDate, license, reuseTerms, pages));
        }
        return List.copyOf(sources);
    }

    private static List<String> parseSourceUrls(
            JsonNode source, Function<String, RuntimeException> failure) {
        List<String> urls = StrictJson.requiredTextArray(source, "sourceUrls", failure);
        if (urls.isEmpty()) {
            throw failure.apply("field 'sourceUrls' must not be empty");
        }
        for (String url : urls) {
            requireHttpUrl(url, "field 'sourceUrls'", failure);
        }
        return urls;
    }

    private static LocalDate parseRetrievalDate(
            JsonNode source, Function<String, RuntimeException> failure) {
        String value = StrictJson.requiredText(source, "retrievalDate", failure);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException error) {
            throw failure.apply("field 'retrievalDate' must be an ISO-8601 date (YYYY-MM-DD)");
        }
    }

    private static List<CorpusManifest.Page> parsePages(
            JsonNode value,
            String sourceLocation,
            Set<String> pageUrls,
            Set<String> pageFiles) {
        if (!value.isArray()) {
            throw failure(sourceLocation, "field 'pages' must be an array");
        }
        if (value.isEmpty()) {
            throw failure(sourceLocation, "field 'pages' must not be empty");
        }
        List<CorpusManifest.Page> pages = new ArrayList<>();
        for (int pageIndex = 0; pageIndex < value.size(); pageIndex++) {
            String location = sourceLocation + ".pages[" + pageIndex + "]";
            Function<String, RuntimeException> failure = message -> failure(location, message);
            JsonNode page = value.get(pageIndex);
            if (!page.isObject()) {
                throw failure.apply("expected a JSON object");
            }
            StrictJson.rejectUnknownFields(page, PAGE_FIELDS, failure);
            String url = StrictJson.requiredText(page, "url", failure);
            requireHttpUrl(url, "field 'url'", failure);
            String file = CorpusPaths.requireSafeRelativeFile(
                    StrictJson.requiredText(page, "file", failure), failure);
            String sha256 = StrictJson.requiredText(page, "sha256", failure);
            if (!SHA256.matcher(sha256).matches()) {
                throw failure.apply("field 'sha256' must be 64 hexadecimal characters");
            }
            if (!pageUrls.add(url)) {
                throw failure.apply("duplicate page URL '" + url + "'");
            }
            if (!pageFiles.add(file)) {
                throw failure.apply("duplicate local filename '" + file + "'");
            }
            pages.add(new CorpusManifest.Page(url, file, sha256.toLowerCase(Locale.ROOT)));
        }
        return List.copyOf(pages);
    }

    private static void requireHttpUrl(
            String value, String field, Function<String, RuntimeException> failure) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException error) {
            throw failure.apply(field + " contains an invalid URL '" + value + "'");
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null) {
            throw failure.apply(field + " must be an absolute HTTP(S) URL: '" + value + "'");
        }
    }

    private static CorpusManifestException manifestFailure(String message) {
        return new CorpusManifestException("corpus manifest: " + message);
    }

    private static CorpusManifestException failure(String location, String message) {
        return new CorpusManifestException("corpus manifest " + location + ": " + message);
    }}
