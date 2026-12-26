package io.github.isinghayush007.hybridrag.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LuceneChunkIndexTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-26T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void indexesAndSearchesChunksWithStoredFields() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking."),
                    chunk("chunk-2", "doc-1", "version-1", 1, "Reactive streams process search pipelines."),
                    chunk("chunk-3", "doc-2", "version-2", 0, "Qdrant stores vector search embeddings.")))
                    .block();

            List<ChunkHit> hits = index.search("Lucene", 5).block();

            assertThat(hits).hasSize(1);
            ChunkHit hit = hits.getFirst();
            assertThat(hit.chunkId()).isEqualTo("chunk-1");
            assertThat(hit.documentId()).isEqualTo("doc-1");
            assertThat(hit.versionId()).isEqualTo("version-1");
            assertThat(hit.text()).isEqualTo("Lucene provides BM25 search ranking.");
            assertThat(hit.score()).isGreaterThan(0.0f);
        }
    }

    @Test
    void deletesOnlyChunksOfTheGivenDocument() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking."),
                    chunk("chunk-2", "doc-1", "version-1", 1, "Reactive streams process search pipelines."),
                    chunk("chunk-3", "doc-2", "version-2", 0, "Qdrant stores vector search embeddings.")))
                    .block();
            assertThat(index.search("search", 10).block()).hasSize(3);

            index.deleteByDocument("doc-1").block();

            assertThat(index.search("Lucene", 10).block()).isEmpty();
            assertThat(index.search("search", 10).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactly("chunk-3");
        }
    }

    @Test
    void emptyIndexReturnsNoHits() {
        try (LuceneChunkIndex index = newIndex()) {
            assertThat(index.search("anything", 10).block()).isEmpty();
        }
    }

    private LuceneChunkIndex newIndex() {
        return new LuceneChunkIndex(new LuceneProperties(tempDir.toString()));
    }

    private static DocumentChunk chunk(
            String chunkId, String documentId, String versionId, int chunkIndex, String text) {
        return new DocumentChunk(
                chunkId,
                documentId,
                versionId,
                chunkIndex,
                "test://docs/" + documentId,
                List.of("Guide", "Section"),
                2,
                text,
                text.split(" ").length,
                "a".repeat(64),
                "config-hash",
                "parser-v1",
                "test-strategy",
                CREATED_AT);
    }
}