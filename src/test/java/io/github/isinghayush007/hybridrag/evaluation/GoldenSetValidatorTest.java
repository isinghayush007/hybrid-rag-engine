package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.Hashing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoldenSetValidatorTest {

    private static final String PAGE_URL = "https://docs.example.test/guide";

    private final GoldenSetValidator validator = new GoldenSetValidator();

    @Test
    void acceptsExactFullDistribution() {
        validator.validateProjections(fullSet("h"), fullSet("f"), ValidationMode.FULL);
    }

    @Test
    void smallModeAllowsTinyStructurallyValidProjections() {
        List<GoldenExample> heading = List.of(
                new GoldenExample("Q?", "A", List.of("h1"), GoldenCategories.DIRECT_FACTUAL, true));
        List<GoldenExample> fixed = List.of(
                new GoldenExample("Q?", "A", List.of("f1"), GoldenCategories.DIRECT_FACTUAL, true));

        validator.validateProjections(heading, fixed, ValidationMode.SMALL);
    }

    @Test
    void rejectsWrongQuestionCountAndDistribution() {
        List<GoldenExample> heading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixed = new ArrayList<>(fullSet("f"));
        heading.removeLast();
        fixed.removeLast();
        assertThatThrownBy(() -> validator.validateProjections(heading, fixed, ValidationMode.FULL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("exactly 100");

        List<GoldenExample> wrongHeading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> wrongFixed = new ArrayList<>(fullSet("f"));
        for (int index = 0; index < 11; index++) {
            wrongHeading.set(index, new GoldenExample(
                    "q" + index, "a", List.of("h-direct-" + index),
                    GoldenCategories.EXACT_IDENTIFIER, true));
            wrongFixed.set(index, new GoldenExample(
                    "q" + index, "a", List.of("f-direct-" + index),
                    GoldenCategories.EXACT_IDENTIFIER, true));
        }
        assertThatThrownBy(() -> validator.validateProjections(wrongHeading, wrongFixed, ValidationMode.FULL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("distribution");
    }

    @Test
    void rejectsUnknownCategoryInFullMode() {
        List<GoldenExample> heading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixed = new ArrayList<>(fullSet("f"));
        heading.set(0, new GoldenExample("q0", "a", List.of("h"), "mystery", true));
        fixed.set(0, new GoldenExample("q0", "a", List.of("f"), "mystery", true));

        assertThatThrownBy(() -> validator.validateProjections(heading, fixed, ValidationMode.FULL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("unknown golden-set category");
    }

    @Test
    void rejectsMultiSectionWithFewerThanTwoGoldChunks() {
        List<GoldenExample> heading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixed = new ArrayList<>(fullSet("f"));
        heading.set(50, new GoldenExample(
                "q50", "a", List.of("h-only"), GoldenCategories.MULTI_SECTION, true));
        fixed.set(50, new GoldenExample(
                "q50", "a", List.of("f-only"), GoldenCategories.MULTI_SECTION, true));

        assertThatThrownBy(() -> validator.validateProjections(heading, fixed, ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("fewer than 2");
    }

    @Test
    void rejectsUnanswerableWithGoldAnswerOrIds() {
        List<GoldenExample> heading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixed = new ArrayList<>(fullSet("f"));
        heading.set(80, new GoldenExample(
                "q80", "leaked", List.of(), GoldenCategories.UNANSWERABLE, false));
        fixed.set(80, new GoldenExample(
                "q80", "leaked", List.of(), GoldenCategories.UNANSWERABLE, false));
        assertThatThrownBy(() -> validator.validateProjections(heading, fixed, ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("gold answer");

        List<GoldenExample> headingIds = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixedIds = new ArrayList<>(fullSet("f"));
        headingIds.set(80, new GoldenExample(
                "q80", null, List.of("h-leak"), GoldenCategories.UNANSWERABLE, false));
        fixedIds.set(80, new GoldenExample(
                "q80", null, List.of("f-leak"), GoldenCategories.UNANSWERABLE, false));
        assertThatThrownBy(() -> validator.validateProjections(headingIds, fixedIds, ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("gold chunk IDs");
    }

    @Test
    void rejectsPairedFilesThatDifferOutsideGoldIds() {
        List<GoldenExample> heading = new ArrayList<>(fullSet("h"));
        List<GoldenExample> fixed = new ArrayList<>(fullSet("f"));
        fixed.set(0, new GoldenExample(
                "different", "a", List.of("f-direct-0"), GoldenCategories.DIRECT_FACTUAL, true));

        assertThatThrownBy(() -> validator.validateProjections(heading, fixed, ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("differ outside gold chunk IDs");
    }

    @Test
    void validateFilesAcceptsFreshMaterialization(@TempDir Path tempDir) throws IOException {
        Fixture fixture = materializeFixture(tempDir);

        validator.validateFiles(
                fixture.corpusManifest(), fixture.corpusRoot(), fixture.goldenDirectory(),
                fixture.config(), ValidationMode.SMALL);
    }

    @Test
    void staleProjectionHashFails(@TempDir Path tempDir) throws IOException {
        Fixture fixture = materializeFixture(tempDir);
        Path heading = fixture.goldenDirectory().resolve(GoldenSetMaterializer.HEADING_FILE);
        String tampered = Files.readString(heading, StandardCharsets.UTF_8).replaceFirst(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                "00000000-0000-0000-0000-000000000000");
        Files.writeString(heading, tampered, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> validator.validateFiles(
                fixture.corpusManifest(), fixture.corpusRoot(), fixture.goldenDirectory(),
                fixture.config(), ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("projection hash");
    }

    @Test
    void staleGoldIdFailsEvenWhenProjectionHashIsRefreshed(@TempDir Path tempDir) throws IOException {
        Fixture fixture = materializeFixture(tempDir);
        GoldenSetMaterializer materializer = new GoldenSetMaterializer(fixture.config());
        GoldenSetManifest manifest = new GoldenSetManifestLoader().load(
                fixture.goldenDirectory().resolve(GoldenSetMaterializer.MANIFEST_FILE));
        List<GoldenExample> heading = new GoldenSetLoader().load(
                fixture.goldenDirectory().resolve(GoldenSetMaterializer.HEADING_FILE));
        GoldenExample original = heading.getFirst();
        List<GoldenExample> tampered = List.of(new GoldenExample(
                original.question(),
                original.goldAnswer(),
                List.of("00000000-0000-0000-0000-000000000000"),
                original.category(),
                original.answerable()));
        String tamperedJsonl = materializer.renderJsonl(tampered);
        Files.writeString(
                fixture.goldenDirectory().resolve(GoldenSetMaterializer.HEADING_FILE),
                tamperedJsonl,
                StandardCharsets.UTF_8);
        GoldenSetManifest.Projection oldHeading = manifest.heading();
        GoldenSetManifest refreshed = new GoldenSetManifest(
                manifest.datasetVersion(),
                manifest.corpusManifestSha256(),
                manifest.questionCount(),
                new GoldenSetManifest.Projection(
                        oldHeading.file(),
                        Hashing.sha256(tamperedJsonl),
                        oldHeading.parserVersion(),
                        oldHeading.chunkingStrategy(),
                        oldHeading.maxTokens(),
                        oldHeading.overlapTokens(),
                        oldHeading.indexConfigHash(),
                        oldHeading.configSha256(),
                        oldHeading.chunkCount()),
                manifest.fixed());
        Files.writeString(
                fixture.goldenDirectory().resolve(GoldenSetMaterializer.MANIFEST_FILE),
                materializer.renderManifest(refreshed),
                StandardCharsets.UTF_8);

        assertThatThrownBy(() -> validator.validateFiles(
                fixture.corpusManifest(), fixture.corpusRoot(), fixture.goldenDirectory(),
                fixture.config(), ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("stale heading chunk ID");
    }

    @Test
    void staleConfigFails(@TempDir Path tempDir) throws IOException {
        Fixture fixture = materializeFixture(tempDir);
        GoldenSetMaterializer.Config changed = new GoldenSetMaterializer.Config(
                fixture.config().headingChunking(),
                new ChunkingConfig(21, 0),
                fixture.config().headingIndexConfigHash(),
                fixture.config().fixedIndexConfigHash());

        assertThatThrownBy(() -> validator.validateFiles(
                fixture.corpusManifest(), fixture.corpusRoot(), fixture.goldenDirectory(),
                changed, ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("config does not match");
    }

    @Test
    void staleCorpusManifestHashFails(@TempDir Path tempDir) throws IOException {
        Fixture fixture = materializeFixture(tempDir);
        Files.writeString(
                fixture.corpusManifest(),
                Files.readString(fixture.corpusManifest(), StandardCharsets.UTF_8) + "\n",
                StandardCharsets.UTF_8);

        assertThatThrownBy(() -> validator.validateFiles(
                fixture.corpusManifest(), fixture.corpusRoot(), fixture.goldenDirectory(),
                fixture.config(), ValidationMode.SMALL))
                .isInstanceOf(GoldenSetValidationException.class)
                .hasMessageContaining("corpus manifest hash");
    }

    private static List<GoldenExample> fullSet(String prefix) {
        List<GoldenExample> examples = new ArrayList<>();
        for (int index = 0; index < 60; index++) {
            examples.add(new GoldenExample(
                    "q" + index, "a", List.of(prefix + "-direct-" + index),
                    GoldenCategories.DIRECT_FACTUAL, true));
        }
        for (int index = 50; index < 70; index++) {
            examples.add(new GoldenExample(
                    "q" + index, "a", List.of(prefix + "-multi-" + index + "-a",
                            prefix + "-multi-" + index + "-b"),
                    GoldenCategories.MULTI_SECTION, true));
        }
        for (int index = 70; index < 80; index++) {
            examples.add(new GoldenExample(
                    "q" + index, "a", List.of(prefix + "-exact-" + index),
                    GoldenCategories.EXACT_IDENTIFIER, true));
        }
        for (int index = 80; index < 90; index++) {
            examples.add(new GoldenExample(
                    "q" + index, null, List.of(), GoldenCategories.UNANSWERABLE, false));
        }
        return examples;
    }

    private static Fixture materializeFixture(Path tempDir) throws IOException {
        Path corpusRoot = tempDir.resolve("corpus");
        Files.createDirectories(corpusRoot);
        String words = java.util.stream.IntStream.range(0, 120)
                .mapToObj(index -> "w" + index)
                .collect(java.util.stream.Collectors.joining(" "));
        byte[] content = ("# Guide\n\n## Alpha\n\n" + words + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(corpusRoot.resolve("guide.md"), content);
        String sha = Hashing.sha256(content);
        Path manifest = tempDir.resolve("corpus-manifest.json");
        Files.writeString(manifest, """
                {"datasetVersion":"test-dataset-v1","sources":[{
                  "product":"Example","productVersion":"1.0",
                  "sourceUrls":["https://docs.example.test/"],
                  "retrievalDate":"2026-12-27","license":"Apache-2.0","reuseTerms":"terms",
                  "pages":[{"url":"%s","file":"guide.md","sha256":"%s"}]}]}
                """.formatted(PAGE_URL, sha), StandardCharsets.UTF_8);
        GoldenSetMaterializer.Config config = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(20, 0),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, "w0 w1", 1)));
        Path goldenDirectory = tempDir.resolve("golden");
        new GoldenSetMaterializer(config).materialize(
                manifest, corpusRoot, List.of(seed), goldenDirectory, ValidationMode.SMALL);
        return new Fixture(manifest, corpusRoot, goldenDirectory, config);
    }

    private record Fixture(
            Path corpusManifest,
            Path corpusRoot,
            Path goldenDirectory,
            GoldenSetMaterializer.Config config) {
    }
}