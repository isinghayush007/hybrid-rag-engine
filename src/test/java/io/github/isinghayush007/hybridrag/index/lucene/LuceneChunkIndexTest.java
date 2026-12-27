package io.github.isinghayush007.hybridrag.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LuceneChunkIndexTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-26T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void freshIndexIsReadable() {
        try (LuceneChunkIndex index = newIndex()) {
            index.checkReadable().block();
        }
    }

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
            assertThat(hit.sourceUri()).isEqualTo("test://docs/doc-1");
            assertThat(hit.headingPath()).containsExactly("Guide", "Section");
            assertThat(hit.pageNumber()).isEqualTo(2);
        }
    }

    @Test
    void searchHitMapsAbsentMetadataToNullAndEmpty() {
        DocumentChunk chunk = new DocumentChunk(
                "chunk-1",
                "doc-1",
                "version-1",
                0,
                null,
                List.of(),
                null,
                "Lucene provides BM25 search ranking.",
                5,
                "a".repeat(64),
                "config-hash",
                "parser-v1",
                "test-strategy",
                CREATED_AT);
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(chunk)).block();

            ChunkHit hit = index.search("Lucene", 5).block().getFirst();

            assertThat(hit.sourceUri()).isEmpty();
            assertThat(hit.headingPath()).isEmpty();
            assertThat(hit.pageNumber()).isNull();
            assertThatThrownBy(() -> hit.headingPath().add("Extra"))
                    .isInstanceOf(UnsupportedOperationException.class);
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
    void reIndexingSameChunkIdReplacesIt() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Original text.")))
                    .block();
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Updated text.")))
                    .block();

            assertThat(index.search("Updated", 10).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactly("chunk-1");
            assertThat(index.search("Original", 10).block()).isEmpty();
        }
    }

    @Test
    void deletesOnlyChunksOfTheGivenVersion() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking."),
                    chunk("chunk-2", "doc-1", "version-2", 0, "Lucene vectors for another version.")))
                    .block();

            index.deleteByVersion("version-1").block();

            assertThat(index.search("Lucene", 10).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactly("chunk-2");
        }
    }

    @Test
    void filtersSearchResultsByVersion() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking."),
                    chunk("chunk-2", "doc-1", "version-2", 1, "Lucene vectors for another version."),
                    chunk("chunk-3", "doc-2", "version-1", 0, "Lucene BM25 ranking details.")))
                    .block();

            List<ChunkHit> unfilteredHits = index.search("Lucene", 10).block();
            List<ChunkHit> versionOneHits = index.search("Lucene", 10, List.of("version-1")).block();

            assertThat(versionOneHits)
                    .extracting(ChunkHit::chunkId)
                    .containsExactlyInAnyOrder("chunk-1", "chunk-3");
            assertThat(versionOneHits)
                    .allSatisfy(hit -> assertThat(hit.score())
                            .isEqualTo(scoreOf(unfilteredHits, hit.chunkId())));
            assertThat(index.search("Lucene", 10, List.of("version-2")).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactly("chunk-2");
            assertThat(index.search("Lucene", 10, List.of("version-1", "version-2")).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactlyInAnyOrder("chunk-1", "chunk-2", "chunk-3");
        }
    }

    @Test
    void filteredSearchEscapesLuceneQuerySyntax() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking.")))
                    .block();

            assertThat(index.search("*:*", 10, List.of("version-1")).block()).isEmpty();
        }
    }

    @Test
    void filteredSearchWithoutVersionIdsReturnsNoHits() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking.")))
                    .block();

            assertThat(index.search("Lucene", 10, List.of()).block()).isEmpty();
            assertThat(index.search("Lucene", 10, null).block()).isEmpty();
        }
    }

    @Test
    void emptyIndexReturnsNoHits() {
        try (LuceneChunkIndex index = newIndex()) {
            assertThat(index.search("anything", 10).block()).isEmpty();
        }
    }

    @Test
    void commitsAndStoresAllChunkMetadata() throws IOException {
        DocumentChunk chunk = chunk(
                "chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking.");
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(chunk)).block();

            try (Directory directory = FSDirectory.open(tempDir);
                    DirectoryReader reader = DirectoryReader.open(directory)) {
                assertThat(reader.numDocs()).isEqualTo(1);
                Document stored = reader.storedFields().document(0);
                assertThat(stored.get("chunk_id")).isEqualTo("chunk-1");
                assertThat(stored.get("document_id")).isEqualTo("doc-1");
                assertThat(stored.get("version_id")).isEqualTo("version-1");
                assertThat(stored.get("text")).isEqualTo("Lucene provides BM25 search ranking.");
                assertThat(stored.get("heading_path")).isEqualTo("Guide > Section");
                assertThat(stored.get("source_uri")).isEqualTo("test://docs/doc-1");
                assertThat(stored.get("page_number")).isEqualTo("2");
                assertThat(stored.get("token_count")).isEqualTo("5");
                assertThat(stored.get("content_sha256")).isEqualTo("a".repeat(64));
                assertThat(stored.get("index_config_hash")).isEqualTo("config-hash");
            }
        }
    }

    @Test
    void closeReleasesWriterAndIsIdempotent() {
        LuceneChunkIndex index = newIndex();
        try {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking.")))
                    .block();
        } finally {
            index.close();
        }
        index.close();

        try (LuceneChunkIndex reopened = newIndex()) {
            assertThat(reopened.search("Lucene", 5).block())
                    .extracting(ChunkHit::chunkId)
                    .containsExactly("chunk-1");
        }
    }

    @Test
    void escapesLuceneQuerySyntax() {
        try (LuceneChunkIndex index = newIndex()) {
            index.indexChunks(List.of(
                    chunk("chunk-1", "doc-1", "version-1", 0, "Lucene provides BM25 search ranking.")))
                    .block();

            assertThat(index.search("*:*", 10).block()).isEmpty();
        }
    }

    private LuceneChunkIndex newIndex() {
        return new LuceneChunkIndex(new LuceneProperties(tempDir.toString()));
    }

    private static float scoreOf(List<ChunkHit> hits, String chunkId) {
        return hits.stream()
                .filter(hit -> hit.chunkId().equals(chunkId))
                .map(ChunkHit::score)
                .findFirst()
                .orElseThrow();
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