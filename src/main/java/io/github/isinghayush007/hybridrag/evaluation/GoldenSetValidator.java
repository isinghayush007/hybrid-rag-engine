package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.Hashing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Validates the paired golden projections and their provenance.
 *
 * <p>Full mode enforces the design's 100-question distribution; small mode keeps the same
 * structural rules (pairing, answerability, category invariants, non-stale IDs) on tiny fixtures.
 */
@Component
public final class GoldenSetValidator {

    private static final int FULL_QUESTION_COUNT = 100;
    private static final int FULL_DIRECT_FACTUAL = 50;
    private static final int FULL_MULTI_SECTION = 20;
    private static final int FULL_EXACT_IDENTIFIER = 10;
    private static final int FULL_UNANSWERABLE = 10;

    private final GoldenSetMaterializer materializer;

    public GoldenSetValidator() {
        this(new GoldenSetMaterializer());
    }

    public GoldenSetValidator(GoldenSetMaterializer materializer) {
        this.materializer = Objects.requireNonNull(materializer, "materializer must not be null");
    }

    /** Distribution, pairing, and answerability checks only; no corpus required. */
    public void validateProjections(
            List<GoldenExample> heading, List<GoldenExample> fixed, ValidationMode mode) {
        if (heading == null || fixed == null) {
            throw new IllegalArgumentException("golden projections must not be null");
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        if (heading.size() != fixed.size()) {
            throw failure("paired projections have different question counts: heading="
                    + heading.size() + ", fixed=" + fixed.size());
        }
        for (int index = 0; index < heading.size(); index++) {
            GoldenExample headingExample = heading.get(index);
            GoldenExample fixedExample = fixed.get(index);
            if (!headingExample.question().equals(fixedExample.question())
                    || !Objects.equals(headingExample.goldAnswer(), fixedExample.goldAnswer())
                    || !headingExample.category().equals(fixedExample.category())
                    || headingExample.answerable() != fixedExample.answerable()) {
                throw failure("paired projections differ outside gold chunk IDs at question "
                        + (index + 1) + " ('" + headingExample.question() + "')");
            }
            validateExample(headingExample, "heading", index);
            validateExample(fixedExample, "fixed", index);
        }
        if (mode == ValidationMode.FULL) {
            validateFullDistribution(heading);
        }
    }

    /** Validates projections plus corpus/config/file hashes and chunk ID freshness. */
    public void validate(
            CorpusManifest corpus,
            Path corpusRoot,
            GoldenSetManifest manifest,
            List<GoldenExample> heading,
            List<GoldenExample> fixed,
            GoldenSetMaterializer.Config expectedConfig,
            ValidationMode mode) throws IOException {
        validate(corpus, Hashing.sha256(StrictJson.write(corpus)), corpusRoot, manifest,
                heading, fixed, expectedConfig, mode);
    }

    public void validate(
            CorpusManifest corpus,
            String corpusManifestSha256,
            Path corpusRoot,
            GoldenSetManifest manifest,
            List<GoldenExample> heading,
            List<GoldenExample> fixed,
            GoldenSetMaterializer.Config expectedConfig,
            ValidationMode mode) throws IOException {
        validateInternal(corpus, corpusManifestSha256, corpusRoot, manifest, heading, fixed,
                expectedConfig, mode, null, null);
    }

    private void validateInternal(
            CorpusManifest corpus,
            String corpusManifestSha256,
            Path corpusRoot,
            GoldenSetManifest manifest,
            List<GoldenExample> heading,
            List<GoldenExample> fixed,
            GoldenSetMaterializer.Config expectedConfig,
            ValidationMode mode,
            String headingFileContent,
            String fixedFileContent) throws IOException {
        validateProjections(heading, fixed, mode);
        if (manifest == null) {
            throw failure("golden-set manifest must not be null");
        }
        if (expectedConfig == null) {
            throw failure("expected materialization config must not be null");
        }
        GoldenSetMaterializer verifier = materializer.config().equals(expectedConfig)
                ? materializer
                : new GoldenSetMaterializer(expectedConfig);
        if (!manifest.datasetVersion().equals(corpus.datasetVersion())) {
            throw failure("stale golden-set manifest: dataset version '"
                    + manifest.datasetVersion() + "' does not match corpus '"
                    + corpus.datasetVersion() + "'");
        }
        if (!manifest.corpusManifestSha256().equalsIgnoreCase(corpusManifestSha256)) {
            throw failure("stale golden-set manifest: corpus manifest hash does not match");
        }
        if (manifest.questionCount() != heading.size()) {
            throw failure("stale golden-set manifest: question count does not match projections");
        }
        verifyProjectionConfig(
                manifest.heading(),
                "heading",
                DocumentChunker.STRATEGY,
                expectedConfig.headingChunking(),
                expectedConfig.headingIndexConfigHash());
        verifyProjectionConfig(
                manifest.fixed(),
                "fixed",
                FixedSizeDocumentChunker.STRATEGY,
                expectedConfig.fixedChunking(),
                expectedConfig.fixedIndexConfigHash());
        verifyProjectionFileHash(
                manifest.heading(),
                headingFileContent == null ? verifier.renderJsonl(heading) : headingFileContent,
                "heading");
        verifyProjectionFileHash(
                manifest.fixed(),
                fixedFileContent == null ? verifier.renderJsonl(fixed) : fixedFileContent,
                "fixed");

        GoldenSetMaterializer.ChunkSets chunkSets = verifier.chunkIds(corpus, corpusRoot);
        if (manifest.heading().chunkCount() != chunkSets.headingChunkIds().size()) {
            throw failure("stale golden-set manifest: heading chunk count does not match corpus");
        }
        if (manifest.fixed().chunkCount() != chunkSets.fixedChunkIds().size()) {
            throw failure("stale golden-set manifest: fixed chunk count does not match corpus");
        }
        verifyGoldIds(heading, chunkSets.headingChunkIds(), "heading");
        verifyGoldIds(fixed, chunkSets.fixedChunkIds(), "fixed");
    }

    /** Loads the corpus manifest, golden manifest, and both JSONL projections from disk. */
    public void validateFiles(
            Path corpusManifestPath,
            Path corpusRoot,
            Path goldenDirectory,
            GoldenSetMaterializer.Config expectedConfig,
            ValidationMode mode) throws IOException {
        byte[] corpusManifestBytes = Files.readAllBytes(corpusManifestPath);
        CorpusManifest corpus = new CorpusManifestLoader().parse(
                new String(corpusManifestBytes, StandardCharsets.UTF_8), mode);
        GoldenSetManifest manifest = new GoldenSetManifestLoader().load(
                goldenDirectory.resolve(GoldenSetMaterializer.MANIFEST_FILE));
        String headingJsonl = readProjection(goldenDirectory, manifest.heading());
        String fixedJsonl = readProjection(goldenDirectory, manifest.fixed());
        List<GoldenExample> heading = new GoldenSetLoader().parse(headingJsonl);
        List<GoldenExample> fixed = new GoldenSetLoader().parse(fixedJsonl);
        validateInternal(
                corpus,
                Hashing.sha256(corpusManifestBytes),
                corpusRoot,
                manifest,
                heading,
                fixed,
                expectedConfig,
                mode,
                headingJsonl,
                fixedJsonl);
    }

    private static String readProjection(
            Path goldenDirectory, GoldenSetManifest.Projection projection) throws IOException {
        Path root = goldenDirectory.toAbsolutePath().normalize();
        Path file = root.resolve(projection.file()).normalize();
        if (!file.startsWith(root)) {
            throw failure("golden projection escapes the output directory: '"
                    + projection.file() + "'");
        }
        if (!Files.isRegularFile(file)) {
            throw failure("golden projection is missing: '" + projection.file() + "'");
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static void verifyProjectionFileHash(
            GoldenSetManifest.Projection projection, String content, String name) {
        String actual = Hashing.sha256(content);
        if (!projection.sha256().equalsIgnoreCase(actual)) {
            throw failure("stale golden-set manifest: " + name + " projection hash does not match");
        }
    }

    private static void verifyProjectionConfig(
            GoldenSetManifest.Projection projection,
            String name,
            String expectedStrategy,
            ChunkingConfig expectedChunking,
            String expectedIndexConfigHash) {
        String expectedConfigSha256 = Hashing.sha256(String.join(
                "|",
                DocumentParserRegistry.PARSER_VERSION,
                expectedStrategy,
                Integer.toString(expectedChunking.maxTokens()),
                Integer.toString(expectedChunking.overlapTokens()),
                expectedIndexConfigHash));
        if (!projection.parserVersion().equals(DocumentParserRegistry.PARSER_VERSION)
                || !projection.chunkingStrategy().equals(expectedStrategy)
                || projection.maxTokens() != expectedChunking.maxTokens()
                || projection.overlapTokens() != expectedChunking.overlapTokens()
                || !projection.indexConfigHash().equals(expectedIndexConfigHash)
                || !projection.configSha256().equalsIgnoreCase(expectedConfigSha256)) {
            throw failure("stale golden-set manifest: " + name + " config does not match");
        }
    }

    private static void verifyGoldIds(
            List<GoldenExample> examples, java.util.Set<String> knownIds, String projection) {
        for (GoldenExample example : examples) {
            for (String id : example.goldChunkIds()) {
                if (!knownIds.contains(id)) {
                    throw failure("stale " + projection + " chunk ID '" + id + "' for question '"
                            + example.question() + "'");
                }
            }
        }
    }

    private static void validateExample(
            GoldenExample example, String projection, int index) {
        String location = projection + " question " + (index + 1) + " ('" + example.question() + "')";
        if (GoldenCategories.isUnanswerable(example.category()) && example.answerable()) {
            throw failure(location + " has unanswerable category but answerable=true");
        }
        if (!example.answerable()) {
            if (example.goldAnswer() != null) {
                throw failure(location + " is unanswerable but has a gold answer");
            }
            if (!example.goldChunkIds().isEmpty()) {
                throw failure(location + " is unanswerable but has gold chunk IDs");
            }
            return;
        }
        if (example.goldChunkIds().isEmpty()) {
            throw failure(location + " is answerable but has no gold chunk IDs");
        }
        if (GoldenCategories.isMultiSection(example.category())
                && example.goldChunkIds().size() < 2) {
            throw failure(location + " is multi-section/multi-document but has fewer than 2 gold chunks");
        }
    }

    private static void validateFullDistribution(List<GoldenExample> examples) {
        if (examples.size() != FULL_QUESTION_COUNT) {
            throw failure("full golden set must contain exactly " + FULL_QUESTION_COUNT
                    + " questions but contains " + examples.size());
        }
        Map<GoldenCategories.Group, Integer> counts = new EnumMap<>(GoldenCategories.Group.class);
        for (GoldenCategories.Group group : GoldenCategories.Group.values()) {
            counts.put(group, 0);
        }
        int answerable = 0;
        for (GoldenExample example : examples) {
            GoldenCategories.Group group = GoldenCategories.group(example.category());
            if (group == GoldenCategories.Group.OTHER) {
                throw failure("unknown golden-set category '" + example.category() + "'");
            }
            counts.merge(group, 1, Integer::sum);
            if (example.answerable()) {
                answerable++;
            }
        }
        // The design names 50 direct / 20 multi / 10 exact / 10 unanswerable, which is 90
        // questions. Full mode is 100 questions with 90 answerable, so the remaining 10
        // answerable questions may fall in any of the three answerable groups.
        if (counts.get(GoldenCategories.Group.UNANSWERABLE) != FULL_UNANSWERABLE) {
            throw failure("full golden set must contain exactly " + FULL_UNANSWERABLE
                    + " unanswerable questions, but was " + counts);
        }
        if (answerable != FULL_QUESTION_COUNT - FULL_UNANSWERABLE) {
            throw failure("full golden set must contain "
                    + (FULL_QUESTION_COUNT - FULL_UNANSWERABLE)
                    + " answerable questions but contains " + answerable);
        }
        if (counts.get(GoldenCategories.Group.DIRECT_FACTUAL) < FULL_DIRECT_FACTUAL
                || counts.get(GoldenCategories.Group.MULTI_SECTION) < FULL_MULTI_SECTION
                || counts.get(GoldenCategories.Group.EXACT_IDENTIFIER) < FULL_EXACT_IDENTIFIER) {
            throw failure("full golden set distribution must include at least "
                    + FULL_DIRECT_FACTUAL + " direct factual, " + FULL_MULTI_SECTION
                    + " multi-section or multi-document, and " + FULL_EXACT_IDENTIFIER
                    + " exact identifier-config-error questions, but was " + counts);
        }
    }

    private static GoldenSetValidationException failure(String message) {
        return new GoldenSetValidationException(message);
    }
}