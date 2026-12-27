package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.document.ChunkContext;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.DocumentChunkSpan;
import io.github.isinghayush007.hybridrag.document.ParsedDocument;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class FixedSizeDocumentChunkerTest {

    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final ChunkContext CONTEXT = new ChunkContext(
            "doc-1", "version-1", "test://doc-1", "baseline-config-hash");

    private final FixedSizeDocumentChunker chunker = new FixedSizeDocumentChunker(
            40, 8, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void splitsTextWithTheProductionTokenWindowSplitter() {
        String text = "alpha beta gamma delta epsilon ".repeat(120);
        ParsedDocument document = new ParsedDocument(
                "Guide",
                List.of(new ParsedDocument.Section(List.of("Guide", "Section"), text, 3)));

        List<DocumentChunk> chunks = chunker.chunk(document, CONTEXT);

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.tokenCount()).isLessThanOrEqualTo(40);
            assertThat(chunk.headingPath()).isEmpty();
            assertThat(chunk.pageNumber()).isNull();
            assertThat(chunk.chunkingStrategy()).isEqualTo(FixedSizeDocumentChunker.STRATEGY);
            assertThat(chunk.indexConfigHash()).isEqualTo("baseline-config-hash");
            assertThat(chunk.createdAt()).isEqualTo(NOW);
        });
        assertThat(chunks).extracting(DocumentChunk::chunkIndex)
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.range(0, chunks.size()).boxed().toList());
        assertThat(chunks).extracting(DocumentChunk::chunkId).doesNotHaveDuplicates();
        assertThat(FixedSizeDocumentChunker.STRATEGY).isNotEqualTo(DocumentChunker.STRATEGY);
    }

    @Test
    void shortTextProducesOneChunkAndBlankTextProducesNone() {
        assertThat(chunker.chunk("short text", CONTEXT)).singleElement().satisfies(chunk -> {
            assertThat(chunk.text()).isEqualTo("short text");
            assertThat(chunk.tokenCount()).isPositive();
        });
        assertThat(chunker.chunk("   ", CONTEXT)).isEmpty();
        assertThat(chunker.chunk(new ParsedDocument("Empty", List.of()), CONTEXT)).isEmpty();
    }

    @Test
    void chunkSpansMatchChunksAndKeepExactOriginalOffsets() {
        String text = "  " + "alpha beta gamma delta epsilon ".repeat(40) + "  ";

        List<DocumentChunk> chunks = chunker.chunk(text, CONTEXT);
        List<DocumentChunkSpan> spans = chunker.chunkSpans(text, CONTEXT);

        assertThat(spans).extracting(DocumentChunkSpan::chunk).isEqualTo(chunks);
        assertThat(spans).isNotEmpty();
        for (DocumentChunkSpan span : spans) {
            assertThat(text.substring(span.start(), span.end())).isEqualTo(span.chunk().text());
        }
    }

    @Test
    void parsedDocumentChunkSpansMatchChunks() {
        ParsedDocument document = new ParsedDocument(
                "Guide",
                List.of(new ParsedDocument.Section(
                        List.of("Guide", "Section"),
                        "alpha beta gamma delta epsilon ".repeat(120),
                        3)));

        assertThat(chunker.chunkSpans(document, CONTEXT))
                .extracting(DocumentChunkSpan::chunk)
                .isEqualTo(chunker.chunk(document, CONTEXT));
    }

    @Test
    void chunkIdsAreDeterministic() {
        String text = "repeatable fixed size baseline text ".repeat(40);
        List<DocumentChunk> first = chunker.chunk(text, CONTEXT);
        List<DocumentChunk> second = chunker.chunk(text, CONTEXT);

        assertThat(first).extracting(DocumentChunk::chunkId)
                .containsExactlyElementsOf(second.stream().map(DocumentChunk::chunkId).toList());
    }
}