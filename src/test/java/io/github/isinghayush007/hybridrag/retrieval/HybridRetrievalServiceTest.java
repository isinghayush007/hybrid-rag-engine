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
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class HybridRetrievalServiceTest {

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
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash"))
                .thenReturn(Flux.just("version-1"));
        when(embeddingClient.embed(List.of("hybrid search")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(luceneIndex.search("hybrid search", 20, List.of("version-1")))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-1", "doc-1", "version-1", "Sparse text", 1.0f,
                                "lucene://doc-1/1", List.of("Guide", "Sparse"), 1),
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-2", "doc-1", "version-1", "Both text", 0.9f,
                                "lucene://doc-1/2", List.of("Guide", "Both"), 2))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(List.of("version-1"))))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                                "chunk-2", "doc-1", "version-1", "Both text", 0.8f,
                                "qdrant://doc-1/2", List.of("Guide", "Both"), 2),
                        new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                                "chunk-3", "doc-1", "version-1", "Dense text", 0.7f,
                                "qdrant://doc-1/3", List.of("Guide", "Dense"), 3))));

        StepVerifier.create(service.retrieve("hybrid search", 10))
                .assertNext(results -> {
                    assertThat(results).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-2", "chunk-1", "chunk-3");
                    assertThat(results.getFirst().text()).isEqualTo("Both text");
                    assertThat(results.getFirst().score()).isGreaterThan(results.get(1).score());
                    assertThat(results.getFirst().sourceUri()).isEqualTo("lucene://doc-1/2");
                    assertThat(results.getFirst().headingPath()).containsExactly("Guide", "Both");
                    assertThat(results.getFirst().pageNumber()).isEqualTo(2);
                    assertThat(results.get(1).sourceUri()).isEqualTo("lucene://doc-1/1");
                    assertThat(results.get(1).headingPath()).containsExactly("Guide", "Sparse");
                    assertThat(results.get(1).pageNumber()).isEqualTo(1);
                    assertThat(results.get(2).sourceUri()).isEqualTo("qdrant://doc-1/3");
                    assertThat(results.get(2).headingPath()).containsExactly("Guide", "Dense");
                    assertThat(results.get(2).pageNumber()).isEqualTo(3);
                })
                .verifyComplete();
        verify(documentRepository).findActiveVersionIds("config-hash");
    }

    @Test
    void retrievedChunksKeepHeadingPathImmutable() {
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash"))
                .thenReturn(Flux.just("version-1"));
        when(embeddingClient.embed(List.of("hybrid search")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        List<String> headingPath = new ArrayList<>(List.of("Guide", "Sparse"));
        when(luceneIndex.search("hybrid search", 20, List.of("version-1")))
                .thenReturn(Mono.just(List.of(
                        new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                                "chunk-1", "doc-1", "version-1", "Sparse text", 1.0f,
                                "lucene://doc-1/1", headingPath, 1))));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(List.of("version-1"))))
                .thenReturn(Mono.just(List.of()));
        headingPath.add("Mutated");

        StepVerifier.create(service.retrieve("hybrid search", 10))
                .assertNext(results -> {
                    assertThat(results.getFirst().headingPath()).containsExactly("Guide", "Sparse");
                    assertThatThrownBy(() -> results.getFirst().headingPath().add("Extra"))
                            .isInstanceOf(UnsupportedOperationException.class);
                })
                .verifyComplete();
    }

    @Test
    void returnsEmptyWhenNoVersionsAreActive() {
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash")).thenReturn(Flux.empty());

        StepVerifier.create(service.retrieve("query", 10))
                .expectNext(List.of())
                .verifyComplete();

        verifyNoInteractions(embeddingClient, luceneIndex, qdrantIndex);
    }

    @Test
    void returnsEmptyForBlankQuery() {
        StepVerifier.create(service.retrieve("  ", 10))
                .expectNext(List.of())
                .verifyComplete();

        verifyNoInteractions(documentRepository, embeddingClient, luceneIndex, qdrantIndex);
    }

    @Test
    void rejectsNonPositiveLimit() {
        assertThatThrownBy(() -> service.retrieve("query", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failsWhenEmbeddingReturnsNothing() {
        when(indexConfig.hash()).thenReturn("config-hash");
        when(documentRepository.findActiveVersionIds("config-hash"))
                .thenReturn(Flux.just("version-1"));
        when(embeddingClient.embed(anyList())).thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.retrieve("query", 10))
                .expectError(IllegalStateException.class)
                .verify();
    }
}