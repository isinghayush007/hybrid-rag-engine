package io.github.isinghayush007.hybridrag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class HybridRetrievalEvaluationModesTest {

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
    void bm25ModeDoesNotEmbedOrCallQdrant() {
        activeVersion();
        when(luceneIndex.search("query", 20, VERSIONS))
                .thenReturn(Mono.just(List.of(luceneHit("chunk-1"), luceneHit("chunk-2"))));

        StepVerifier.create(service.retrieveBm25("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).isEmpty();
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-1", "chunk-2");
                    assertThat(result.chunks().getFirst().score()).isGreaterThan(0.0);
                })
                .verifyComplete();

        verifyNoInteractions(embeddingClient, qdrantIndex);
    }

    @Test
    void bm25ModeHonorsCandidateDepth() {
        activeVersion();
        when(luceneIndex.search("query", 7, VERSIONS)).thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.retrieveBm25("query", 5, 7))
                .assertNext(result -> assertThat(result.chunks()).isEmpty())
                .verifyComplete();

        verify(luceneIndex).search("query", 7, VERSIONS);
        verifyNoInteractions(embeddingClient, qdrantIndex);
    }

    @Test
    void denseModeDoesNotCallLucene() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(qdrantIndex.search(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of(qdrantHit("chunk-3"))));

        StepVerifier.create(service.retrieveDense("query", 10))
                .assertNext(result -> {
                    assertThat(result.degraded()).isEmpty();
                    assertThat(result.chunks()).extracting(RetrievedChunk::chunkId)
                            .containsExactly("chunk-3");
                })
                .verifyComplete();

        verifyNoInteractions(luceneIndex);
    }

    @Test
    void denseExactUsesExactSearchWithoutLucene() {
        activeVersion();
        when(embeddingClient.embed(List.of("query")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(qdrantIndex.searchExact(any(float[].class), eq(20), eq(VERSIONS)))
                .thenReturn(Mono.just(List.of(qdrantHit("chunk-4"))));

        StepVerifier.create(service.retrieveDenseExact("query", 10))
                .assertNext(result -> assertThat(result.chunks())
                        .extracting(RetrievedChunk::chunkId)
                        .containsExactly("chunk-4"))
                .verifyComplete();

        verify(qdrantIndex).searchExact(any(float[].class), eq(20), eq(VERSIONS));
        verifyNoInteractions(luceneIndex);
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