package io.github.isinghayush007.hybridrag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneSearchException;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class HybridRetrievalServiceTest {

    private static final List<String> VERSIONS = List.of("version-1");

    private final OpenAiEmbeddingClient embeddingClient =
            org.mockito.Mockito.mock(OpenAiEmbeddingClient.class);
    private final LuceneChunkIndex luceneIndex = org.mockito.Mockito.mock(LuceneChunkIndex.class);
    private final QdrantChunkIndex qdrantIndex = org.mockito.Mockito.mock(QdrantChunkIndex.class);
    private final DocumentRepository documentRepository =
            org.mockito.Mockito.mock(DocumentRepository.class);
    private final IndexConfig indexConfig = org.mockito.Mockito.mock(IndexConfig.class);
    private final HybridRetrievalService service = new HybridRetrievalService(
            embeddingClient,
            luceneIndex,
            qdrantIndex,
            documentRepository,
            indexConfig,
            new ReciprocalRankFusion());

    @Test
    void fusesSparseAndDenseResults() {
        activeVersion();
        when(embeddingClient.embed(List.of("hybrid search")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("hybrid search", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-1", "doc-1", "version-1", "Sparse text", 1.0f,
                                "lucene://doc-1/1", List.of("Guide", "Sparse"), 1),
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-2", "doc-1", "version-1", "Both text", 0.9f,
                                "lucene://doc-1/2", List.of("Guide", "Both"), 2))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                                "chunk-2", "doc-1", "version-1", "Both text", 0.8f,
                                "qdrant://doc-1/2", List.of("Guide", "Both"), 2),
                        new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                                "chunk-3", "doc-1", "version-1", "Dense text", 0.7f,
                                "qdrant://doc-1/3", List.of("Guide", "Dense"), 3))));

        StepVerifier.create(service.retrieve("hybrid search", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).isEmpty();
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-2", "chunk-1", "chunk-3");
                    assertThat(result.chunks().getFirst().text()).isEqualTo("Both text");
                    assertThat(result.chunks().getFirst().score())
                            .isGreaterThan(result.chunks().get(1).score());
                    assertThat(result.chunks().getFirst().sourceUri()).isEqualTo("lucene://doc-1/2");
                    assertThat(result.chunks().getFirst().headingPath()).containsExactly("Guide", "Both");
                    assertThat(result.chunks().getFirst().pageNumber()).isEqualTo(2);
                    assertThat(result.chunks().get(1).sourceUri()).isEqualTo("lucene://doc-1/1");
                    assertThat(result.chunks().get(1).headingPath()).containsExactly("Guide", "Sparse");
                    assertThat(result.chunks().get(1).pageNumber()).isEqualTo(1);
                    assertThat(result.chunks().get(2).sourceUri()).isEqualTo("qdrant://doc-1/3");
                    assertThat(result.chunks().get(2).headingPath()).containsExactly("Guide", "Dense");
                    assertThat(result.chunks().get(2).pageNumber()).isEqualTo(3);
                })
                .verifyComplete();
        verify(documentRepository).findActiveVersionIds("config-hash");
    }

    @Test
    void retrievedChunksKeepHeadingPathImmutable() {
        activeVersion();
        when(embeddingClient.embed(List.of("hybrid search")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        List<String> headingPath = new ArrayList<>(List.of("Guide", "Sparse"));
        when(luceneIndex.search("hybrid search", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-1", "doc-1", "version-1", "Sparse text", 1.0f,
                                "lucene://doc-1/1", headingPath, 1))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of()));
        headingPath.add("Mutated");

        StepVerifier.create(service.retrieve("hybrid search", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).isEmpty();
                    assertThat(result.chunks().getFirst().headingPath())
                            .containsExactly("Guide", "Sparse");
                    assertThatThrownBy(() -> result.chunks().getFirst().headingPath().add("Extra"))
                            .isInstanceOf(UnsupportedOperationException.class);
                })
                .verifyComplete();
    }

    @Test
    void fallsBackToSparseWhenQueryEmbeddingFails() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.error(new OpenAiEmbeddingClient.OpenAiEmbeddingException("down")));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).containsExactly("dense");
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-1");
                })
                .verifyComplete();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void fallsBackToSparseWhenEmbeddingPayloadIsMalformed() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.error(new OpenAiEmbeddingClient.OpenAiEmbeddingException(
                        "OpenAI embeddings response did not contain data")));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).containsExactly("dense");
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-1");
                })
                .verifyComplete();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void fallsBackToSparseWhenQueryEmbeddingReturnsNothing() {
        activeVersion();
        when(embeddingClient.embed(anyList())).thenReturn(Mono.just(List.of()));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).containsExactly("dense");
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-1");
                })
                .verifyComplete();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void fallsBackToSparseWhenQdrantFails() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.error(new QdrantException(HttpStatus.SERVICE_UNAVAILABLE)));

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).containsExactly("dense");
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-1");
                })
                .verifyComplete();
    }

    @Test
    void fallsBackToDenseWhenLuceneFails() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.error(new LuceneSearchException("Lucene search failed")));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of(qdrantHit("chunk-3"))));

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).containsExactly("sparse");
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-3");
                })
                .verifyComplete();
    }

    @Test
    void failsWhenBothRetrieversFail() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.error(new LuceneSearchException("Lucene search failed")));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.error(new QdrantException(HttpStatus.SERVICE_UNAVAILABLE)));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(RetrievalUnavailableException.class)
                .verify();
    }

    @Test
    void failsWhenEmbeddingAndSparseRetrieverFail() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.error(new OpenAiEmbeddingClient.OpenAiEmbeddingException("down")));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.error(new LuceneSearchException("Lucene search failed")));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(RetrievalUnavailableException.class)
                .verify();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void propagatesUnexpectedSparseFailure() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.error(new IllegalStateException("programming bug")));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of(qdrantHit("chunk-3"))));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(IllegalStateException.class)
                .verify();
    }

    @Test
    void propagatesUnexpectedEmbeddingFailure() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.error(new IllegalArgumentException("programming bug")));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(IllegalArgumentException.class)
                .verify();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void propagatesUnexpectedQdrantFailure() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.error(new NullPointerException("programming bug")));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(NullPointerException.class)
                .verify();
    }

    @Test
    void returnsEmptyWhenNoVersionsAreActive() {
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash")).thenReturn(Flux.empty());

        StepVerifier.create(service.retrieve("query", 10))
                .assertNext(result -> {
                    assertThat(result.chunks()).isEmpty();
                    assertThat(result.degraded()).isEmpty();
                })
                .verifyComplete();

        verifyNoInteractions(embeddingClient, luceneIndex, qdrantIndex);
    }

    @Test
    void returnsEmptyForBlankQuery() {
        StepVerifier.create(service.retrieve("  ", 10))
                .assertNext(result -> {
                    assertThat(result.chunks()).isEmpty();
                    assertThat(result.degraded()).isEmpty();
                })
                .verifyComplete();

        verifyNoInteractions(documentRepository, embeddingClient, luceneIndex, qdrantIndex);
    }

    @Test
    void rejectsNonPositiveLimit() {
        assertThatThrownBy(() -> service.retrieve("query", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void activeVersion() {
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash"))
                .thenReturn(Flux.just("version-1"));
    }

    private static io.github.isinghayush007.hybridrag.index.lucene.ChunkHit luceneHit(
            String chunkId) {
        return new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                chunkId,
                "doc-1",
                "version-1",
                "Sparse text",
                1.0f,
                "lucene://doc-1/1",
                List.of("Guide", "Sparse"),
                1);
    }

    private static io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit qdrantHit(
            String chunkId) {
        return new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                chunkId,
                "doc-1",
                "version-1",
                "Dense text",
                0.9f,
                "qdrant://doc-1/1",
                List.of("Guide", "Dense"),
                1);
    }
}