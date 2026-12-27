package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneProperties;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.rerank.CohereRerankClient;
import io.github.isinghayush007.hybridrag.rerank.RerankResult;
import io.github.isinghayush007.hybridrag.retrieval.HybridRetrievalService;
import io.github.isinghayush007.hybridrag.retrieval.ReciprocalRankFusion;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalResult;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalUnavailableException;
import io.github.isinghayush007.hybridrag.retrieval.RetrievedChunk;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class EvaluationRetrieverTest {

    @TempDir
    java.nio.file.Path tempDir;

    private final OpenAiEmbeddingClient embeddingClient = mock(OpenAiEmbeddingClient.class);
    private final CohereRerankClient rerankClient = mock(CohereRerankClient.class);
    private final ReciprocalRankFusion fusion = new ReciprocalRankFusion();

    @Test
    void runsAllFiveModesAndExactBaseline() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, baselineLucene, baselineQdrant, false);

        when(baselineLucene.search("question", 20))
                .thenReturn(Mono.just(List.of(luceneHit("baseline-1"))));
        when(embeddingClient.embed(List.of("question")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(baselineQdrant.search(any(float[].class), eq(20)))
                .thenReturn(Mono.just(List.of(qdrantHit("baseline-2"))));
        when(retrievalService.retrieveBm25("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("bm25-1")), List.of())));
        when(retrievalService.retrieveDense("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("dense-1")), List.of())));
        when(retrievalService.retrieve("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("hybrid-1")), List.of())));
        when(retrievalService.retrieve("question", 20))
                .thenReturn(Mono.just(new RetrievalResult(
                        List.of(chunk("candidate-1"), chunk("candidate-2")), List.of())));
        when(rerankClient.rerank(eq("question"), anyList(), eq(10)))
                .thenReturn(Mono.just(List.of(
                        new RerankResult(1, 0.95), new RerankResult(0, 0.5))));
        when(retrievalService.retrieveDenseExact("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("exact-1")), List.of())));

        StepVerifier.create(retriever.retrieve("question"))
                .assertNext(result -> {
                    assertThat(result.modes()).containsOnlyKeys(RetrievalMode.values());
                    assertThat(result.rankedChunkIds(RetrievalMode.FIXED_SIZE_BASELINE))
                            .containsExactly("baseline-1", "baseline-2");
                    assertThat(result.rankedChunkIds(RetrievalMode.BM25_ONLY))
                            .containsExactly("bm25-1");
                    assertThat(result.rankedChunkIds(RetrievalMode.DENSE_ONLY))
                            .containsExactly("dense-1");
                    assertThat(result.rankedChunkIds(RetrievalMode.HYBRID_RRF))
                            .containsExactly("hybrid-1");
                    assertThat(result.rankedChunkIds(RetrievalMode.HYBRID_RRF_RERANK))
                            .containsExactly("candidate-2", "candidate-1");
                    assertThat(result.exactChunkIds()).containsExactly("exact-1");
                    assertThat(result.exactError()).isNull();
                    assertThat(result.latencies()).containsOnlyKeys(RetrievalMode.values());
                    assertThat(result.degradations()).containsOnlyKeys(RetrievalMode.values());
                    assertThat(result.errors()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void bm25ModeOnlyCallsBm25() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, mock(LuceneChunkIndex.class), mock(QdrantChunkIndex.class), false);
        when(retrievalService.retrieveBm25("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("bm25-1")), List.of())));

        StepVerifier.create(retriever.retrieve("question", RetrievalMode.BM25_ONLY))
                .assertNext(result -> {
                    assertThat(result.chunkIds()).containsExactly("bm25-1");
                    assertThat(result.error()).isNull();
                })
                .verifyComplete();

        verify(retrievalService).retrieveBm25("question", 10);
        verifyNoInteractions(embeddingClient, rerankClient);
    }

    @Test
    void denseModeOnlyCallsDense() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, mock(LuceneChunkIndex.class), mock(QdrantChunkIndex.class), false);
        when(retrievalService.retrieveDense("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("dense-1")), List.of())));

        StepVerifier.create(retriever.retrieve("question", RetrievalMode.DENSE_ONLY))
                .assertNext(result -> assertThat(result.chunkIds()).containsExactly("dense-1"))
                .verifyComplete();

        verify(retrievalService).retrieveDense("question", 10);
        verifyNoInteractions(embeddingClient, rerankClient);
    }

    @Test
    void fixedBaselineUsesOnlyBaselineIndexes() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, baselineLucene, baselineQdrant, false);
        when(baselineLucene.search("question", 20))
                .thenReturn(Mono.just(List.of(luceneHit("base-1"))));
        when(embeddingClient.embed(List.of("question")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(baselineQdrant.search(any(float[].class), eq(20)))
                .thenReturn(Mono.just(List.of(qdrantHit("base-2"))));

        StepVerifier.create(retriever.retrieve("question", RetrievalMode.FIXED_SIZE_BASELINE))
                .assertNext(result -> {
                    assertThat(result.chunkIds()).containsExactly("base-1", "base-2");
                    assertThat(result.degraded()).isEmpty();
                    assertThat(result.error()).isNull();
                })
                .verifyComplete();

        verify(baselineLucene).search("question", 20);
        verify(baselineQdrant).search(any(float[].class), eq(20));
        verifyNoInteractions(retrievalService, rerankClient);
    }

    @Test
    void rerankFailureFallsBackToHybridOrderAndMarksDegraded() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, mock(LuceneChunkIndex.class), mock(QdrantChunkIndex.class), false);
        when(retrievalService.retrieve("question", 20))
                .thenReturn(Mono.just(new RetrievalResult(
                        List.of(chunk("candidate-1"), chunk("candidate-2")), List.of("dense"))));
        when(rerankClient.rerank(eq("question"), anyList(), eq(10)))
                .thenReturn(Mono.error(new CohereRerankClient.CohereRerankException("down")));

        StepVerifier.create(retriever.retrieve("question", RetrievalMode.HYBRID_RRF_RERANK))
                .assertNext(result -> {
                    assertThat(result.chunkIds()).containsExactly("candidate-1", "candidate-2");
                    assertThat(result.degraded()).containsExactly("dense", "rerank");
                    assertThat(result.error()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void modeErrorsAreCapturedInsteadOfFailingTheRun() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, mock(LuceneChunkIndex.class), mock(QdrantChunkIndex.class), false);
        when(retrievalService.retrieveBm25("question", 10))
                .thenReturn(Mono.error(new RetrievalUnavailableException()));

        StepVerifier.create(retriever.retrieve("question", RetrievalMode.BM25_ONLY))
                .assertNext(result -> {
                    assertThat(result.successful()).isFalse();
                    assertThat(result.chunkIds()).isEmpty();
                    assertThat(result.error()).contains("RetrievalUnavailableException");
                })
                .verifyComplete();
    }

    @Test
    void baselineIndexingNeverTouchesProductionIndexes() {
        OpenAiEmbeddingClient embeddingClient = mock(OpenAiEmbeddingClient.class);
        LuceneChunkIndex productionLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex productionQdrant = mock(QdrantChunkIndex.class);
        DocumentRepository repository = mock(DocumentRepository.class);
        IndexConfig indexConfig = mock(IndexConfig.class);
        HybridRetrievalService productionRetrieval = new HybridRetrievalService(
                embeddingClient,
                productionLucene,
                productionQdrant,
                repository,
                indexConfig,
                fusion);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                productionRetrieval, baselineLucene, baselineQdrant, false);
        DocumentChunk chunk = documentChunk("baseline-chunk");
        List<float[]> embeddings = List.<float[]>of(new float[] {0.1f, 0.2f});
        when(baselineLucene.indexChunks(List.of(chunk))).thenReturn(Mono.empty());
        when(baselineQdrant.ensureCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.upsert(List.of(chunk), embeddings)).thenReturn(Mono.empty());

        StepVerifier.create(retriever.indexBaseline(List.of(chunk), embeddings))
                .verifyComplete();

        verify(baselineLucene).indexChunks(List.of(chunk));
        verify(baselineQdrant).ensureCollection();
        verify(baselineQdrant).upsert(List.of(chunk), embeddings);
        verifyNoInteractions(productionLucene, productionQdrant, embeddingClient);
    }

    @Test
    void rebuildClearsOnlyBaselineStores() {
        LuceneChunkIndex productionLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex productionQdrant = mock(QdrantChunkIndex.class);
        HybridRetrievalService productionRetrieval = new HybridRetrievalService(
                embeddingClient,
                productionLucene,
                productionQdrant,
                mock(DocumentRepository.class),
                mock(IndexConfig.class),
                fusion);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                productionRetrieval, baselineLucene, baselineQdrant, true);
        DocumentChunk chunk = documentChunk("baseline-chunk");
        List<float[]> embeddings = List.<float[]>of(new float[] {0.1f, 0.2f});
        when(baselineLucene.deleteAll()).thenReturn(Mono.empty());
        when(baselineLucene.indexChunks(List.of(chunk))).thenReturn(Mono.empty());
        when(baselineQdrant.deleteCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.ensureCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.upsert(List.of(chunk), embeddings)).thenReturn(Mono.empty());

        StepVerifier.create(retriever.indexBaseline(List.of(chunk), embeddings))
                .verifyComplete();

        verify(baselineLucene).deleteAll();
        verify(baselineQdrant).deleteCollection();
        verifyNoInteractions(productionLucene, productionQdrant);
    }

    @Test
    void baselineBatchingResetsOnceAndWritesBoundedUpserts() {
        HybridRetrievalService productionRetrieval = mock(HybridRetrievalService.class);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                productionRetrieval, baselineLucene, baselineQdrant, false);
        List<DocumentChunk> chunks = List.of(
                documentChunk("c1"), documentChunk("c2"), documentChunk("c3"),
                documentChunk("c4"), documentChunk("c5"));
        List<float[]> embeddings = List.of(
                new float[] {0.1f}, new float[] {0.2f}, new float[] {0.3f},
                new float[] {0.4f}, new float[] {0.5f});
        when(baselineLucene.deleteAll()).thenReturn(Mono.empty());
        when(baselineLucene.indexChunks(anyList())).thenReturn(Mono.empty());
        when(baselineQdrant.deleteCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.ensureCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.upsert(anyList(), anyList())).thenReturn(Mono.empty());

        StepVerifier.create(retriever.indexBaselineInBatches(chunks, embeddings, 2, true))
                .verifyComplete();

        verify(baselineLucene).deleteAll();
        verify(baselineQdrant).deleteCollection();
        verify(baselineQdrant).ensureCollection();
        verify(baselineLucene, org.mockito.Mockito.times(3)).indexChunks(anyList());
        verify(baselineQdrant, org.mockito.Mockito.times(3)).upsert(anyList(), anyList());
    }

    @Test
    void rejectsBaselineSharingProductionCollectionOrPath() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationProperties sameCollection = properties(
                tempDir.resolve("baseline-lucene").toString(), "production_collection", false);
        EvaluationProperties samePath = properties(
                tempDir.resolve("production-lucene").toString(), "baseline_collection", false);

        assertThatThrownBy(() -> new EvaluationRetriever(
                sameCollection,
                ragProperties(),
                new LuceneProperties(tempDir.resolve("production-lucene").toString()),
                embeddingClient,
                rerankClient,
                retrievalService,
                fusion,
                baselineLucene,
                baselineQdrant))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("collection");

        assertThatThrownBy(() -> new EvaluationRetriever(
                samePath,
                ragProperties(),
                new LuceneProperties(tempDir.resolve("production-lucene").toString()),
                embeddingClient,
                rerankClient,
                retrievalService,
                fusion,
                baselineLucene,
                baselineQdrant))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("path");
    }

    @Test
    void exactBaselineUsesMetricDepthWhenCandidateDepthIsSmaller() {
        HybridRetrievalService retrievalService = mock(HybridRetrievalService.class);
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                retrievalService, baselineLucene, baselineQdrant, false);
        List<RetrievedChunk> exact = java.util.stream.IntStream.range(0, 10)
                .mapToObj(index -> chunk("exact-" + index))
                .toList();
        when(retrievalService.retrieveDenseExact("question", 10))
                .thenReturn(Mono.just(new RetrievalResult(exact, List.of())));
        when(retrievalService.retrieveBm25("question", 10, 5))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("bm25-1")), List.of())));
        when(retrievalService.retrieveDense("question", 10, 5))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("dense-1")), List.of())));
        when(retrievalService.retrieveHybridRrf("question", 10, 5))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("hybrid-1")), List.of())));
        when(retrievalService.retrieveHybridRrf("question", 5, 5))
                .thenReturn(Mono.just(new RetrievalResult(List.of(chunk("candidate-1")), List.of())));
        when(rerankClient.rerank(eq("question"), anyList(), eq(10)))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(baselineLucene.search("question", 5)).thenReturn(Mono.just(List.of()));
        when(embeddingClient.embed(List.of("question")))
                .thenReturn(Mono.just(List.of(new float[] {0.1f, 0.2f})));
        when(baselineQdrant.search(any(float[].class), eq(5))).thenReturn(Mono.just(List.of()));

        StepVerifier.create(retriever.retrieve("question", 5, 10))
                .assertNext(result -> assertThat(result.exactChunkIds()).hasSize(10))
                .verifyComplete();

        verify(retrievalService).retrieveDenseExact("question", 10);
    }

    @Test
    void emptyRebuildClearsAndRecreatesBaselineStores() {
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                mock(HybridRetrievalService.class), baselineLucene, baselineQdrant, true);
        when(baselineLucene.deleteAll()).thenReturn(Mono.empty());
        when(baselineQdrant.deleteCollection()).thenReturn(Mono.empty());
        when(baselineQdrant.ensureCollection()).thenReturn(Mono.empty());

        StepVerifier.create(retriever.indexBaseline(List.of(), List.of()))
                .verifyComplete();

        verify(baselineLucene).deleteAll();
        verify(baselineQdrant).deleteCollection();
        verify(baselineQdrant).ensureCollection();
        verify(baselineLucene, org.mockito.Mockito.never()).indexChunks(anyList());
        verify(baselineQdrant, org.mockito.Mockito.never()).upsert(anyList(), anyList());
    }

    @Test
    void emptyNonRebuildLeavesBaselineUntouched() {
        LuceneChunkIndex baselineLucene = mock(LuceneChunkIndex.class);
        QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
        EvaluationRetriever retriever = retriever(
                mock(HybridRetrievalService.class), baselineLucene, baselineQdrant, false);

        StepVerifier.create(retriever.indexBaseline(List.of(), List.of()))
                .verifyComplete();

        verifyNoInteractions(baselineLucene, baselineQdrant);
    }

    private EvaluationRetriever retriever(
            HybridRetrievalService retrievalService,
            LuceneChunkIndex baselineLucene,
            QdrantChunkIndex baselineQdrant,
            boolean rebuild) {
        return new EvaluationRetriever(
                properties(
                        tempDir.resolve("baseline-lucene").toString(),
                        "baseline_collection",
                        rebuild),
                ragProperties(),
                new LuceneProperties(tempDir.resolve("production-lucene").toString()),
                embeddingClient,
                rerankClient,
                retrievalService,
                fusion,
                baselineLucene,
                baselineQdrant);
    }

    private static EvaluationProperties properties(
            String baselineLucenePath, String baselineQdrantCollection, boolean rebuild) {
        return new EvaluationProperties(
                false,
                "./corpus",
                "./golden.jsonl",
                "./output",
                1,
                20,
                10,
                baselineLucenePath,
                baselineQdrantCollection,
                rebuild,
                false);
    }

    private static RagProperties ragProperties() {
        return new RagProperties(
                new RagProperties.Storage("./data/documents"),
                new RagProperties.Chunking(400, 60),
                new RagProperties.Embedding("text-embedding-3-small", 3),
                new RagProperties.Qdrant("http://localhost:6333", "production_collection"),
                new RagProperties.Upload(1024),
                new RagProperties.Ingestion(4, 100));
    }

    private static RetrievedChunk chunk(String chunkId) {
        return new RetrievedChunk(
                chunkId,
                "doc-1",
                "version-1",
                "text for " + chunkId,
                0.5,
                "test://doc-1",
                List.of("Guide"),
                1);
    }

    private static DocumentChunk documentChunk(String chunkId) {
        return new DocumentChunk(
                chunkId,
                "doc-1",
                "version-1",
                0,
                "test://doc-1",
                List.of(),
                null,
                "baseline text",
                2,
                "a".repeat(64),
                "baseline-config",
                "v1",
                FixedSizeDocumentChunker.STRATEGY,
                Instant.parse("2026-12-27T00:00:00Z"));
    }

    private static io.github.isinghayush007.hybridrag.index.lucene.ChunkHit luceneHit(
            String chunkId) {
        return new io.github.isinghayush007.hybridrag.index.lucene.ChunkHit(
                chunkId,
                "doc-1",
                "version-1",
                "Sparse text",
                1.0f,
                "test://doc-1",
                List.of(),
                null);
    }

    private static io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit qdrantHit(
            String chunkId) {
        return new io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit(
                chunkId,
                "doc-1",
                "version-1",
                "Dense text",
                0.9f,
                "test://doc-1",
                List.of(),
                null);
    }
}