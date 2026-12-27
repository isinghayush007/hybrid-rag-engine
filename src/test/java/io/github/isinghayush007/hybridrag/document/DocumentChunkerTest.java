package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DocumentChunkerTest {

    private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void createsDeterministicHeadingAwareChunksWithOverlap() {
        String text = IntStream.range(0, 250)
                .mapToObj(index -> "word" + index)
                .collect(Collectors.joining(" "));
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide", "Install"), text, 3)));
        ChunkContext context = new ChunkContext("doc-1", "version-1", "guide.md", "config-hash");
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(30, 6), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(document, context);
        List<DocumentChunk> repeated = chunker.chunk(document, context);

        assertThat(chunks).hasSizeGreaterThan(1).isEqualTo(repeated);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.tokenCount()).isLessThanOrEqualTo(30);
            assertThat(chunk.headingPath()).containsExactly("Guide", "Install");
            assertThat(chunk.pageNumber()).isEqualTo(3);
            assertThat(chunk.contentSha256()).hasSize(64);
            assertThat(chunk.indexConfigHash()).isEqualTo("config-hash");
            assertThat(chunk.parserVersion()).isEqualTo(DocumentParserRegistry.PARSER_VERSION);
            assertThat(chunk.chunkingStrategy()).isEqualTo(DocumentChunker.STRATEGY);
            assertThat(chunk.createdAt()).isEqualTo(NOW);
        });
        assertThat(chunks).extracting(DocumentChunk::chunkIndex)
                .containsExactlyElementsOf(IntStream.range(0, chunks.size()).boxed().toList());
        assertThat(chunks).extracting(DocumentChunk::chunkId).doesNotHaveDuplicates();
        assertThat(chunks.getFirst().text()).startsWith("word0");
        assertThat(chunks.getLast().text()).contains("word249");
        assertThat(sharesAWord(chunks.get(0).text(), chunks.get(1).text())).isTrue();
    }

    @Test
    void packsAdjacentSmallSectionsUnderTheSameHeading() {
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide", "Install"), "First paragraph.", null),
                new ParsedDocument.Section(List.of("Guide", "Install"), "Second paragraph.", null),
                new ParsedDocument.Section(List.of("Guide", "Install"), "Third paragraph.", null)));
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(400, 60), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(
                document, new ChunkContext("doc-1", "version-1", "guide.md", "config-hash"));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.getFirst().text())
                .contains("First paragraph.")
                .contains("Second paragraph.")
                .contains("Third paragraph.");
    }

    @Test
    void doesNotPackAcrossHeadingBoundaries() {
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide", "One"), "First section.", null),
                new ParsedDocument.Section(List.of("Guide", "Two"), "Second section.", null)));
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(400, 60), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(
                document, new ChunkContext("doc-1", "version-1", "guide.md", "config-hash"));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).headingPath()).containsExactly("Guide", "One");
        assertThat(chunks.get(1).headingPath()).containsExactly("Guide", "Two");
    }

    @Test
    void doesNotSplitUnicodeCodePoints() {
        String text = "你好世界".repeat(200);
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide"), text, null)));
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(20, 5), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(
                document, new ChunkContext("doc-1", "version-1", "guide.md", "config-hash"));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.tokenCount()).isLessThanOrEqualTo(20);
            assertThat(chunk.text()).doesNotContain("�");
        });
    }

    @Test
    void displayHeadingPathSkipsBlankLevels() {
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide", "", "Deep"), "Body text.", null)));
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(400, 60), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(
                document, new ChunkContext("doc-1", "version-1", "guide.md", "config-hash"));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.getFirst().headingPath()).containsExactly("Guide", "", "Deep");
        assertThat(chunks.getFirst().displayHeadingPath()).containsExactly("Guide", "Deep");
    }

    @Test
    void largeHeadinglessGroupSplitsWithinBudget() {
        String text = IntStream.range(0, 5_000)
                .mapToObj(index -> "token" + index)
                .collect(Collectors.joining(" "));
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of(), text, null)));
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(50, 10), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(
                document, new ChunkContext("doc-1", "version-1", "guide.md", "config-hash"));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.tokenCount()).isLessThanOrEqualTo(50));
        assertThat(chunks.getLast().text()).contains("token4999");
    }

    @Test
    void chunkSpansMatchChunksAndExposeExactGroupSpans() {
        String first = IntStream.range(0, 200)
                .mapToObj(index -> "word" + index)
                .collect(Collectors.joining(" "));
        String second = IntStream.range(200, 400)
                .mapToObj(index -> "word" + index)
                .collect(Collectors.joining(" "));
        ParsedDocument document = new ParsedDocument("Guide", List.of(
                new ParsedDocument.Section(List.of("Guide", "Install"), first, null),
                new ParsedDocument.Section(List.of("Guide", "Install"), second, null),
                new ParsedDocument.Section(List.of("Guide", "Other"), "other section", null)));
        ChunkContext context = new ChunkContext("doc-1", "version-1", "guide.md", "config-hash");
        DocumentChunker chunker = new DocumentChunker(new ChunkingConfig(30, 6), CLOCK);

        List<DocumentChunk> chunks = chunker.chunk(document, context);
        List<DocumentChunkSpan> spans = chunker.chunkSpans(document, context);

        assertThat(spans).extracting(DocumentChunkSpan::chunk).isEqualTo(chunks);
        String groupText = first + "\n\n" + second;
        assertThat(spans).isNotEmpty();
        for (DocumentChunkSpan span : spans) {
            if (span.chunk().headingPath().equals(List.of("Guide", "Install"))) {
                assertThat(groupText.substring(span.start(), span.end()))
                        .isEqualTo(span.chunk().text());
            }
        }
    }

    @Test
    void validatesChunkingConfiguration() {
        assertThatThrownBy(() -> new ChunkingConfig(0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChunkingConfig(100, 100))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private boolean sharesAWord(String first, String second) {
        Set<String> words = Arrays.stream(first.split("\\s+")).collect(Collectors.toSet());
        return Arrays.stream(second.split("\\s+")).anyMatch(words::contains);
    }
}
