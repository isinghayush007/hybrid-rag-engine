package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.isinghayush007.hybridrag.document.ChunkContext;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.DocumentIdentity;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.ParsedDocument;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoldenSetMaterializerTest {

    private static final String PAGE_URL = "https://docs.example.test/guide";
    private static final String FILE = "guide.md";

    @TempDir
    Path tempDir;

    private Path corpusRoot;
    private CorpusManifest corpus;
    private byte[] content;
    private GoldenSetMaterializer.Config config;

    @BeforeEach
    void setUp() throws IOException {
        corpusRoot = tempDir.resolve("corpus");
        Files.createDirectories(corpusRoot);
        String words = IntStream.range(0, 300)
                .mapToObj(index -> "w" + index)
                .collect(java.util.stream.Collectors.joining(" "));
        useCorpus("# Guide\n\n## Alpha\n\n" + words + "\n");
        config = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(20, 0),
                "heading-config-hash",
                "fixed-config-hash");
    }

    private void useCorpus(String markdown) throws IOException {
        content = markdown.getBytes(StandardCharsets.UTF_8);
        Files.write(corpusRoot.resolve(FILE), content);
        corpus = new CorpusManifest("test-dataset-v1", List.of(new CorpusManifest.Source(
                "Example",
                "1.0",
                List.of("https://docs.example.test/"),
                LocalDate.parse("2026-12-27"),
                "Apache-2.0",
                "test terms",
                List.of(new CorpusManifest.Page(PAGE_URL, FILE, Hashing.sha256(content))))));
    }

    @Test
    void resolvesAnchorsIntoDifferentHeadingAndFixedProjections() throws IOException {
        List<DocumentChunk> fixedChunks = fixedChunks(config.fixedChunking());
        String evidence = firstWords(fixedChunks.getFirst().text(), 2);
        GoldenSeed seed = new GoldenSeed(
                "What is the first token?",
                "w0",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, evidence, 1)));

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(config).plan(corpus, corpusRoot, List.of(seed));

        GoldenExample heading = result.headingExamples().getFirst();
        GoldenExample fixed = result.fixedExamples().getFirst();
        assertThat(heading.question()).isEqualTo(seed.question());
        assertThat(heading.goldAnswer()).isEqualTo("w0");
        assertThat(heading.category()).isEqualTo(GoldenCategories.DIRECT_FACTUAL);
        assertThat(heading.answerable()).isTrue();
        assertThat(heading.goldChunkIds()).isNotEmpty();
        assertThat(fixed.goldChunkIds()).isNotEmpty();
        assertThat(heading.goldChunkIds()).isNotEqualTo(fixed.goldChunkIds());
        assertThat(result.headingJsonl()).contains("\"goldChunkIds\":[\"");
        assertThat(result.manifest().questionCount()).isEqualTo(1);
        assertThat(result.manifest().heading().sha256()).hasSize(64);
        assertThat(result.manifest().fixed().sha256()).hasSize(64);
        new GoldenSetValidator(new GoldenSetMaterializer(config))
                .validateProjections(
                        result.headingExamples(), result.fixedExamples(), ValidationMode.SMALL);
    }

    @Test
    void resolvesEvidenceSpanningAdjacentFixedChunksToAllCoveringChunks() throws IOException {
        List<DocumentChunk> fixedChunks = fixedChunksFor(config);
        String evidence = lastWord(fixedChunks.get(0).text()) + " "
                + firstWord(fixedChunks.get(1).text());
        GoldenSeed seed = seed(evidence, 1);

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(config).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactly(
                        fixedChunks.get(0).chunkId(),
                        fixedChunks.get(1).chunkId());
    }

    @Test
    void alignsChunksToTheirOwnSectionsWhenLaterTextIsASubstring() throws IOException {
        useCorpus("# Guide\n\n## A\n\nabcdef\n\n## B\n\nbcd\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(2, 0),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "A"), null, "bcd", 1)));
        List<DocumentChunk> headingChunks = headingChunksFor(chunkConfig);
        List<DocumentChunk> fixedChunks = fixedChunksFor(chunkConfig);
        assertThat(headingChunks).extracting(DocumentChunk::text)
                .containsExactly("abcdef", "bcd");
        assertThat(fixedChunks).extracting(DocumentChunk::text)
                .containsExactly("abcdef", "bcd");

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(chunkConfig).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.headingExamples().getFirst().goldChunkIds())
                .containsExactly(headingChunks.getFirst().chunkId());
        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactly(fixedChunks.getFirst().chunkId());
    }

    @Test
    void doesNotBridgeGapsThatAreNotCanonicalSpaces() throws IOException {
        assertUnbridgeableGap((char) 0x2028);
        assertUnbridgeableGap((char) 0x001C);
    }

    private void assertUnbridgeableGap(char separator) throws IOException {
        useCorpus("# Guide\n\n## Alpha\n\nab" + separator + "cd\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(1, 0),
                "heading-config-hash",
                "fixed-config-hash");
        String evidence = "ab" + separator + "cd";
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, evidence, 1)));

        assertThatThrownBy(() -> new GoldenSetMaterializer(chunkConfig)
                .plan(corpus, corpusRoot, List.of(seed)))
                .isInstanceOf(GoldenSetMaterializationException.class)
                .hasMessageContaining("incomplete fixed chunk coverage")
                .hasMessageContaining("gap at");
    }

    @Test
    void resolvesEvidenceDuplicatedByFixedOverlapToAllGoldChunks() throws IOException {
        GoldenSetMaterializer.Config overlapping = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(20, 10),
                "heading-config-hash",
                "fixed-config-hash");
        List<DocumentChunk> fixedChunks = fixedChunksFor(overlapping);
        String evidence = firstWords(fixedChunks.get(1).text(), 2);
        assertThat(fixedChunks.getFirst().text()).contains(evidence);
        GoldenSeed seed = seed(evidence, 1);

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(overlapping).plan(corpus, corpusRoot, List.of(seed));

        List<String> expectedIds = fixedChunks.stream()
                .filter(chunk -> EvidenceText.normalize(chunk.text())
                        .contains(EvidenceText.normalize(evidence)))
                .map(DocumentChunk::chunkId)
                .distinct()
                .toList();
        assertThat(expectedIds).hasSizeGreaterThan(1);
        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactlyElementsOf(expectedIds);
    }

    @Test
    void identicalAdjacentFixedChunksMapToDistinctRanges() throws IOException {
        useCorpus("# Guide\n\n## Alpha\n\nabc abc abc\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(1, 0),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, "abc", 3)));
        List<DocumentChunk> fixedChunks = fixedChunksFor(chunkConfig);
        assertThat(fixedChunks).extracting(DocumentChunk::text)
                .containsExactly("abc", "abc", "abc");

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(chunkConfig).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactlyElementsOf(
                        fixedChunks.stream().map(DocumentChunk::chunkId).toList());
    }

    @Test
    void laterIdenticalFixedChunkResolvesWithoutBleedingFromEarlierChunk() throws IOException {
        useCorpus("# Guide\n\n## Alpha\n\nabc\n\n## Beta\n\nabc\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(1, 0),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Beta"), null, "abc", 1)));
        List<DocumentChunk> fixedChunks = fixedChunksFor(chunkConfig);
        assertThat(fixedChunks).extracting(DocumentChunk::text).containsExactly("abc", "abc");

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(chunkConfig).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactly(fixedChunks.get(1).chunkId());
    }

    @Test
    void resolvesEvidenceDuplicatedByHeadingOverlapToAllGoldChunks() throws IOException {
        GoldenSetMaterializer.Config productionChunking = new GoldenSetMaterializer.Config(
                ChunkingConfig.defaults(),
                new ChunkingConfig(1_000, 0),
                "heading-config-hash",
                "fixed-config-hash");
        List<DocumentChunk> headingChunks = headingChunksFor(productionChunking);
        assertThat(headingChunks).hasSizeGreaterThan(1);
        String evidence = firstWords(headingChunks.get(1).text(), 2);
        assertThat(headingChunks.getFirst().text()).contains(evidence);
        GoldenSeed seed = seed(evidence, 1);

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(productionChunking).plan(corpus, corpusRoot, List.of(seed));

        List<String> expectedIds = headingChunks.stream()
                .filter(chunk -> EvidenceText.normalize(chunk.text())
                        .contains(EvidenceText.normalize(evidence)))
                .map(DocumentChunk::chunkId)
                .distinct()
                .toList();
        assertThat(expectedIds).hasSizeGreaterThan(1);
        assertThat(result.headingExamples().getFirst().goldChunkIds())
                .containsExactlyElementsOf(expectedIds);
    }

    @Test
    void resolvesMultiOccurrenceAnchorWhenOneOccurrenceSpansChunks() throws IOException {
        List<String> words = new ArrayList<>(IntStream.range(0, 60)
                .mapToObj(index -> "w" + index)
                .toList());
        words.addAll(38, List.of("needle", "haystack"));
        words.addAll(20, List.of("needle", "haystack"));
        words.add("needle");
        useCorpus("# Guide\n\n## Alpha\n\n" + String.join(" ", words)
                + "\n\n## Beta\n\nhaystack beta gamma\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(20, 10),
                new ChunkingConfig(1_000, 0),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, null, null, "needle haystack", 3)));
        List<DocumentChunk> headingChunks = headingChunksFor(chunkConfig);
        List<String> expectedIds = new ArrayList<>(headingChunks.stream()
                .filter(chunk -> EvidenceText.normalize(chunk.text()).contains("needle haystack"))
                .map(DocumentChunk::chunkId)
                .toList());
        assertThat(expectedIds).hasSize(4);
        // The first occurrence's last word also begins the next overlapping chunk.
        assertThat(headingChunks.get(5).text()).startsWith("haystack");
        expectedIds.add(headingChunks.get(5).chunkId());
        expectedIds.add(headingChunks.get(headingChunks.size() - 2).chunkId());
        expectedIds.add(headingChunks.getLast().chunkId());

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(chunkConfig).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.headingExamples().getFirst().goldChunkIds())
                .containsExactlyInAnyOrderElementsOf(expectedIds);
    }

    @Test
    void resolvesOnlyScopedChunksWhenEvidenceAlsoOccursOutsideScope() throws IOException {
        String alpha = IntStream.range(0, 120)
                .mapToObj(index -> "w" + index)
                .collect(java.util.stream.Collectors.joining(" "));
        String beta = IntStream.range(120, 240)
                .mapToObj(index -> "w" + index)
                .collect(java.util.stream.Collectors.joining(" "));
        useCorpus("# Guide\n\n## Alpha\n\nneedle haystack " + alpha
                + "\n\n## Beta\n\n" + beta + " needle haystack\n");
        GoldenSetMaterializer.Config chunkConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(1_000, 0),
                new ChunkingConfig(20, 10),
                "heading-config-hash",
                "fixed-config-hash");
        GoldenSeed seed = new GoldenSeed(
                "Question?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, "needle haystack", 1)));
        List<DocumentChunk> fixedChunks = fixedChunksFor(chunkConfig);
        assertThat(fixedChunks).anySatisfy(chunk -> {
            assertThat(chunk.chunkIndex()).isGreaterThan(0);
            assertThat(EvidenceText.normalize(chunk.text())).contains("needle haystack");
        });

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(chunkConfig).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.fixedExamples().getFirst().goldChunkIds())
                .containsExactly(fixedChunks.getFirst().chunkId());
    }

    @Test
    void rejectsAnchorWhoseExpectedSourceMatchCountIsTooHigh() {
        String evidence = firstWords(fixedChunks(config.fixedChunking()).getFirst().text(), 2);
        GoldenSeed seed = seed(evidence, 2);

        assertThatThrownBy(() -> new GoldenSetMaterializer(config)
                .plan(corpus, corpusRoot, List.of(seed)))
                .isInstanceOf(GoldenSetMaterializationException.class)
                .hasMessageContaining("expected 2 match(es)")
                .hasMessageContaining("found 1");
    }

    @Test
    void rejectsAnchorWhoseExpectedSourceMatchCountIsTooLow() {
        GoldenSeed seed = seed("w1", 1);

        assertThatThrownBy(() -> new GoldenSetMaterializer(config)
                .plan(corpus, corpusRoot, List.of(seed)))
                .isInstanceOf(GoldenSetMaterializationException.class)
                .hasMessageContaining("expected 1 match(es)")
                .hasMessageContaining("found 111");
    }

    @Test
    void rejectsCorpusChecksumMismatch() throws IOException {
        Files.writeString(corpusRoot.resolve(FILE), "tampered", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new GoldenSetMaterializer(config)
                .plan(corpus, corpusRoot, List.of(seed("w0", 1))))
                .isInstanceOf(GoldenSetMaterializationException.class)
                .hasMessageContaining("checksum mismatch");
    }

    @Test
    void unanswerableSeedProducesEmptyPairedProjections() throws IOException {
        GoldenSeed seed = new GoldenSeed(
                "Is there a hidden admin password?",
                null,
                List.of(),
                GoldenCategories.UNANSWERABLE,
                false,
                List.of());

        GoldenSetMaterializer.MaterializationResult result =
                new GoldenSetMaterializer(config).plan(corpus, corpusRoot, List.of(seed));

        assertThat(result.headingExamples().getFirst().goldChunkIds()).isEmpty();
        assertThat(result.fixedExamples().getFirst().goldChunkIds()).isEmpty();
        assertThat(result.headingExamples().getFirst().goldAnswer()).isNull();
    }

    @Test
    void regenerationIsByteIdentical() throws IOException {
        GoldenSeed answerable = seed(firstWords(fixedChunks(config.fixedChunking()).getFirst().text(), 2), 1);
        GoldenSeed unanswerable = new GoldenSeed(
                "Unanswerable?", null, List.of(), GoldenCategories.UNANSWERABLE, false, List.of());
        GoldenSetMaterializer materializer = new GoldenSetMaterializer(config);
        Path first = tempDir.resolve("first");
        Path second = tempDir.resolve("second");

        materializer.materialize(corpus, corpusRoot, List.of(answerable, unanswerable), first);
        materializer.materialize(corpus, corpusRoot, List.of(answerable, unanswerable), second);

        for (String file : List.of(
                GoldenSetMaterializer.HEADING_FILE,
                GoldenSetMaterializer.FIXED_FILE,
                GoldenSetMaterializer.MANIFEST_FILE)) {
            assertThat(Files.readAllBytes(first.resolve(file)))
                    .as(file)
                    .isEqualTo(Files.readAllBytes(second.resolve(file)));
        }
    }

    private GoldenSeed seed(String evidence, int expectedMatchCount) {
        return new GoldenSeed(
                "Question about " + evidence + "?",
                "answer",
                List.of(),
                GoldenCategories.DIRECT_FACTUAL,
                true,
                List.of(new GoldenSeed.EvidenceAnchor(
                        PAGE_URL, List.of("Guide", "Alpha"), null, evidence, expectedMatchCount)));
    }

    private List<DocumentChunk> fixedChunks(ChunkingConfig chunking) {
        try {
            ParsedDocument parsed = new DocumentParserRegistry().parse(FILE, null, content, PAGE_URL);
            return new FixedSizeDocumentChunker(chunking)
                    .chunk(parsed, new ChunkContext("doc", "version", PAGE_URL, "config"));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private List<DocumentChunk> fixedChunksFor(GoldenSetMaterializer.Config config) {
        try {
            String documentId = DocumentIdentity.documentId(PAGE_URL);
            String versionId = DocumentIdentity.versionId(
                    documentId, Hashing.sha256(content), config.fixedIndexConfigHash());
            return new FixedSizeDocumentChunker(config.fixedChunking()).chunk(
                    parseCorpus(),
                    new ChunkContext(
                            documentId, versionId, PAGE_URL, config.fixedIndexConfigHash()));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private List<DocumentChunk> headingChunksFor(GoldenSetMaterializer.Config config) {
        try {
            String documentId = DocumentIdentity.documentId(PAGE_URL);
            String versionId = DocumentIdentity.versionId(
                    documentId, Hashing.sha256(content), config.headingIndexConfigHash());
            return new DocumentChunker(config.headingChunking()).chunk(
                    parseCorpus(),
                    new ChunkContext(
                            documentId, versionId, PAGE_URL, config.headingIndexConfigHash()));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private ParsedDocument parseCorpus() throws IOException {
        return new DocumentParserRegistry().parse(FILE, null, content, PAGE_URL);
    }

    private static String firstWord(String text) {
        return text.split(" ")[0];
    }

    private static String firstWords(String text, int count) {
        String[] words = text.split(" ");
        return String.join(" ", java.util.Arrays.copyOf(words, count));
    }

    private static String lastWord(String text) {
        String[] words = text.split(" ");
        return words[words.length - 1];
    }
}