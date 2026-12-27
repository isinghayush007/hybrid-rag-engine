package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.diagnostics.ErrorSanitizer;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneProperties;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneSearchException;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantException;
import io.github.isinghayush007.hybridrag.rerank.CohereRerankClient;
import io.github.isinghayush007.hybridrag.retrieval.FusedChunk;
import io.github.isinghayush007.hybridrag.retrieval.HybridRetrievalService;
import io.github.isinghayush007.hybridrag.retrieval.ReciprocalRankFusion;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalResult;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalUnavailableException;
import io.github.isinghayush007.hybridrag.retrieval.RetrievedChunk;
import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.codec.DecodingException;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

/**
 * Runs the five retrieval configurations used by the offline evaluation report.
 *
 * <p>The fixed-size baseline is deliberately isolated: its chunks live only in the configured
 * baseline Lucene directory and Qdrant collection. It is never registered in PostgreSQL and never
 * written to the production indexes.
 */
@Service
public class EvaluationRetriever implements AutoCloseable {

    private static final int RRF_K = 60;
    private static final int DEFAULT_CANDIDATE_DEPTH = 20;
    private static final String DENSE = "dense";
    private static final String SPARSE = "sparse";
    private static final String RERANK = "rerank";

    private final EvaluationProperties properties;
    private final RagProperties ragProperties;
    private final LuceneProperties luceneProperties;
    private final OpenAiEmbeddingClient embeddingClient;
    private final CohereRerankClient rerankClient;
    private final HybridRetrievalService retrievalService;
    private final ReciprocalRankFusion fusion;
    private final Supplier<LuceneChunkIndex> baselineLuceneFactory;
    private final Supplier<QdrantChunkIndex> baselineQdrantFactory;

    private volatile LuceneChunkIndex baselineLucene;
    private volatile QdrantChunkIndex baselineQdrant;

    @Autowired
    public EvaluationRetriever(
            EvaluationProperties properties,
            RagProperties ragProperties,
            LuceneProperties luceneProperties,
            OpenAiEmbeddingClient embeddingClient,
            CohereRerankClient rerankClient,
            HybridRetrievalService retrievalService,
            ReciprocalRankFusion fusion,
            WebClient.Builder webClientBuilder,
            ObjectMapper objectMapper) {
        this(
                properties,
                ragProperties,
                luceneProperties,
                embeddingClient,
                rerankClient,
                retrievalService,
                fusion,
                () -> new LuceneChunkIndex(
                        new LuceneProperties(properties.baselineLucenePath())),
                () -> new QdrantChunkIndex(
                        webClientBuilder.clone(),
                        ragProperties,
                        objectMapper,
                        properties.baselineQdrantCollection()));
    }

    /** Test/embedded constructor with pre-built baseline indexes. */
    public EvaluationRetriever(
            EvaluationProperties properties,
            RagProperties ragProperties,
            LuceneProperties luceneProperties,
            OpenAiEmbeddingClient embeddingClient,
            CohereRerankClient rerankClient,
            HybridRetrievalService retrievalService,
            ReciprocalRankFusion fusion,
            LuceneChunkIndex baselineLucene,
            QdrantChunkIndex baselineQdrant) {
        this(
                properties,
                ragProperties,
                luceneProperties,
                embeddingClient,
                rerankClient,
                retrievalService,
                fusion,
                () -> baselineLucene,
                () -> baselineQdrant);
    }

    private EvaluationRetriever(
            EvaluationProperties properties,
            RagProperties ragProperties,
            LuceneProperties luceneProperties,
            OpenAiEmbeddingClient embeddingClient,
            CohereRerankClient rerankClient,
            HybridRetrievalService retrievalService,
            ReciprocalRankFusion fusion,
            Supplier<LuceneChunkIndex> baselineLuceneFactory,
            Supplier<QdrantChunkIndex> baselineQdrantFactory) {
        this.properties = properties;
        this.ragProperties = ragProperties;
        this.luceneProperties = luceneProperties;
        this.embeddingClient = embeddingClient;
        this.rerankClient = rerankClient;
        this.retrievalService = retrievalService;
        this.fusion = fusion;
        this.baselineLuceneFactory = baselineLuceneFactory;
        this.baselineQdrantFactory = baselineQdrantFactory;
        validateBaselineIsolation();
    }

    public String baselineLucenePath() {
        return properties.baselineLucenePath();
    }

    public String baselineQdrantCollection() {
        return properties.baselineQdrantCollection();
    }

    public LuceneChunkIndex baselineLuceneIndex() {
        LuceneChunkIndex current = baselineLucene;
        if (current == null) {
            synchronized (this) {
                if (baselineLucene == null) {
                    baselineLucene = baselineLuceneFactory.get();
                }
                current = baselineLucene;
            }
        }
        return current;
    }

    public QdrantChunkIndex baselineQdrantIndex() {
        QdrantChunkIndex current = baselineQdrant;
        if (current == null) {
            synchronized (this) {
                if (baselineQdrant == null) {
                    baselineQdrant = baselineQdrantFactory.get();
                }
                current = baselineQdrant;
            }
        }
        return current;
    }

    /**
     * Writes fixed-size baseline chunks only to the isolated baseline indexes.
     *
     * <p>When {@code rag.evaluation.rebuild=true}, the baseline stores are cleared first.
     */
    public Mono<Void> indexBaseline(List<DocumentChunk> chunks, List<float[]> embeddings) {
        return indexBaseline(chunks, embeddings, properties.rebuild());
    }

    /**
     * Indexes the isolated fixed baseline, optionally clearing both stores first. Callers that
     * detect a corpus/config marker mismatch pass {@code reset=true} so a non-matching index is
     * never appended to.
     */
    public Mono<Void> indexBaseline(
            List<DocumentChunk> chunks, List<float[]> embeddings, boolean reset) {
        return indexBaselineInBatches(chunks, embeddings, Integer.MAX_VALUE, reset);
    }

    /**
     * Indexes the isolated baseline in bounded batches. The stores are reset and the collection
     * is ensured once, then each batch is written to Lucene and Qdrant, so a corpus-sized upsert
     * never becomes one oversized Qdrant request.
     */
    public Mono<Void> indexBaselineInBatches(
            List<DocumentChunk> chunks, List<float[]> embeddings, int batchSize) {
        return indexBaselineInBatches(chunks, embeddings, batchSize, properties.rebuild());
    }

    public Mono<Void> indexBaselineInBatches(
            List<DocumentChunk> chunks,
            List<float[]> embeddings,
            int batchSize,
            boolean reset) {
        if (chunks == null || embeddings == null || chunks.size() != embeddings.size()) {
            return Mono.error(new IllegalArgumentException(
                    "chunks and embeddings must have equal sizes"));
        }
        if (batchSize < 1) {
            return Mono.error(new IllegalArgumentException("batchSize must be positive"));
        }
        return Mono.defer(() -> {
            if (chunks.isEmpty() && !reset) {
                return Mono.empty();
            }
            Mono<Void> clear = reset
                    ? baselineLuceneIndex().deleteAll()
                            .then(baselineQdrantIndex().deleteCollection())
                    : Mono.empty();
            Mono<Void> setup = clear.then(baselineQdrantIndex().ensureCollection());
            if (chunks.isEmpty()) {
                // Rebuild must clear stale baseline data even when the new corpus is empty.
                return setup;
            }
            Mono<Void> chain = setup;
            for (int start = 0; start < chunks.size(); start += batchSize) {
                int end = (int) Math.min((long) chunks.size(), (long) start + batchSize);
                List<DocumentChunk> chunkBatch = chunks.subList(start, end);
                List<float[]> embeddingBatch = embeddings.subList(start, end);
                chain = chain.then(baselineLuceneIndex().indexChunks(chunkBatch))
                        .then(baselineQdrantIndex().upsert(chunkBatch, embeddingBatch));
            }
            return chain;
        });
    }

    public Mono<Void> indexFixedBaseline(List<DocumentChunk> chunks, List<float[]> embeddings) {
        return indexBaseline(chunks, embeddings);
    }

    /** Runs all five modes and the exact dense baseline for one question. */
    public Mono<EvaluationRetrievalResult> retrieve(String question) {
        return retrieve(question, properties.candidateDepth(), properties.metricDepth());
    }

    public Mono<EvaluationRetrievalResult> retrieve(
            String question, int candidateDepth, int metricDepth) {
        requireQuestion(question);
        requireDepths(candidateDepth, metricDepth);
        Mono<ModeRetrievalResult> fixedBaseline = runMode(
                () -> fixedBaseline(question, candidateDepth, metricDepth));
        Mono<ModeRetrievalResult> bm25 = runMode(
                () -> productionMode(RetrievalMode.BM25_ONLY, question, candidateDepth, metricDepth));
        Mono<ModeRetrievalResult> dense = runMode(
                () -> productionMode(RetrievalMode.DENSE_ONLY, question, candidateDepth, metricDepth));
        Mono<ModeRetrievalResult> hybrid = runMode(
                () -> productionMode(RetrievalMode.HYBRID_RRF, question, candidateDepth, metricDepth));
        Mono<ModeRetrievalResult> rerank = runMode(
                () -> rerankMode(question, candidateDepth, metricDepth));
        Mono<ExactOutcome> exact = runExact(question, metricDepth);

        Mono<List<ModeRetrievalResult>> modes = Mono.zip(
                List.of(fixedBaseline, bm25, dense, hybrid, rerank),
                tuple -> List.of(
                        (ModeRetrievalResult) tuple[0],
                        (ModeRetrievalResult) tuple[1],
                        (ModeRetrievalResult) tuple[2],
                        (ModeRetrievalResult) tuple[3],
                        (ModeRetrievalResult) tuple[4]));
        return Mono.zip(modes, exact, (modeResults, exactOutcome) -> {
            java.util.Map<RetrievalMode, ModeRetrievalResult> byMode = new java.util.EnumMap<>(
                    RetrievalMode.class);
            byMode.put(RetrievalMode.FIXED_SIZE_BASELINE, modeResults.get(0));
            byMode.put(RetrievalMode.BM25_ONLY, modeResults.get(1));
            byMode.put(RetrievalMode.DENSE_ONLY, modeResults.get(2));
            byMode.put(RetrievalMode.HYBRID_RRF, modeResults.get(3));
            byMode.put(RetrievalMode.HYBRID_RRF_RERANK, modeResults.get(4));
            return new EvaluationRetrievalResult(
                    question,
                    exactOutcome.chunkIds(),
                    exactOutcome.latencyMs(),
                    exactOutcome.error(),
                    byMode);
        });
    }

    public Mono<EvaluationRetrievalResult> retrieveAll(String question) {
        return retrieve(question);
    }

    /**
     * Runs only Qdrant's exact (brute-force) dense search for the HNSW recall baseline. The
     * returned {@link ModeRetrievalResult} carries the exact ranking, latency, and any failure.
     */
    public Mono<ModeRetrievalResult> retrieveExactBaseline(String question) {
        return retrieveExactBaseline(question, properties.metricDepth());
    }

    public Mono<ModeRetrievalResult> retrieveExactBaseline(String question, int metricDepth) {
        requireQuestion(question);
        if (metricDepth < 1) {
            throw new IllegalArgumentException("metricDepth must be positive");
        }
        return runExact(question, metricDepth).map(outcome -> outcome.error() == null
                ? ModeRetrievalResult.success(outcome.chunkIds(), outcome.latencyMs(), List.of())
                : ModeRetrievalResult.failure(outcome.latencyMs(), outcome.error()));
    }

    /** Alias for callers that name the exact baseline as a retrieval operation. */
    public Mono<ModeRetrievalResult> retrieveExact(String question) {
        return retrieveExactBaseline(question);
    }

    public Mono<ModeRetrievalResult> retrieveExact(String question, int metricDepth) {
        return retrieveExactBaseline(question, metricDepth);
    }

    /** Runs a single mode, useful for focused evaluation and isolation checks. */
    public Mono<ModeRetrievalResult> retrieve(String question, RetrievalMode mode) {
        return retrieve(question, mode, properties.candidateDepth(), properties.metricDepth());
    }

    public Mono<ModeRetrievalResult> retrieve(
            String question, RetrievalMode mode, int candidateDepth, int metricDepth) {
        requireQuestion(question);
        requireDepths(candidateDepth, metricDepth);
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        return runMode(() -> switch (mode) {
            case FIXED_SIZE_BASELINE -> fixedBaseline(question, candidateDepth, metricDepth);
            case BM25_ONLY, DENSE_ONLY, HYBRID_RRF ->
                    productionMode(mode, question, candidateDepth, metricDepth);
            case HYBRID_RRF_RERANK -> rerankMode(question, candidateDepth, metricDepth);
        });
    }

    public Mono<ModeRetrievalResult> retrieveMode(String question, RetrievalMode mode) {
        return retrieve(question, mode);
    }

    public Mono<ModeRetrievalResult> retrieveMode(
            String question, RetrievalMode mode, int candidateDepth, int metricDepth) {
        return retrieve(question, mode, candidateDepth, metricDepth);
    }

    private Mono<ModeOutcome> productionMode(
            RetrievalMode mode, String question, int candidateDepth, int metricDepth) {
        Mono<RetrievalResult> retrieval = switch (mode) {
            case BM25_ONLY -> bm25(question, candidateDepth, metricDepth);
            case DENSE_ONLY -> dense(question, candidateDepth, metricDepth);
            case HYBRID_RRF -> productionHybrid(question, candidateDepth, metricDepth);
            default -> throw new IllegalArgumentException("Not a production mode: " + mode);
        };
        return retrieval.map(this::toOutcome);
    }

    private Mono<RetrievalResult> bm25(String question, int candidateDepth, int metricDepth) {
        return candidateDepth == DEFAULT_CANDIDATE_DEPTH
                ? retrievalService.retrieveBm25(question, metricDepth)
                : retrievalService.retrieveBm25(question, metricDepth, candidateDepth);
    }

    private Mono<RetrievalResult> dense(String question, int candidateDepth, int metricDepth) {
        return candidateDepth == DEFAULT_CANDIDATE_DEPTH
                ? retrievalService.retrieveDense(question, metricDepth)
                : retrievalService.retrieveDense(question, metricDepth, candidateDepth);
    }

    /**
     * Uses the existing production entry point at the standard depth so the hybrid mode measures
     * exactly the shipped path; custom depths use the explicit evaluation overload.
     */
    private Mono<RetrievalResult> productionHybrid(
            String question, int candidateDepth, int metricDepth) {
        return candidateDepth == DEFAULT_CANDIDATE_DEPTH
                ? retrievalService.retrieve(question, metricDepth)
                : retrievalService.retrieveHybridRrf(question, metricDepth, candidateDepth);
    }

    private Mono<RetrievalResult> rerankCandidates(String question, int candidateDepth) {
        return candidateDepth == DEFAULT_CANDIDATE_DEPTH
                ? retrievalService.retrieve(question, candidateDepth)
                : retrievalService.retrieveHybridRrf(question, candidateDepth, candidateDepth);
    }

    private Mono<ModeOutcome> rerankMode(
            String question, int candidateDepth, int metricDepth) {
        return rerankCandidates(question, candidateDepth)
                .flatMap(hybrid -> {
                    List<RetrievedChunk> candidates = hybrid.chunks();
                    if (candidates.isEmpty()) {
                        return Mono.just(new ModeOutcome(List.of(), hybrid.degraded()));
                    }
                    List<String> documents = candidates.stream()
                            .map(RetrievedChunk::text)
                            .toList();
                    return rerankClient.rerank(question, documents, metricDepth)
                            .switchIfEmpty(Mono.error(
                                    new CohereRerankClient.CohereRerankException(
                                            "Cohere rerank returned no results")))
                            .map(results -> {
                                if (results.isEmpty()) {
                                    throw new CohereRerankClient.CohereRerankException(
                                            "Cohere rerank returned no results");
                                }
                                List<String> ids = results.stream()
                                        .map(result -> candidates.get(result.index()).chunkId())
                                        .distinct()
                                        .limit(metricDepth)
                                        .toList();
                                return new ModeOutcome(ids, hybrid.degraded());
                            })
                            .onErrorResume(
                                    CohereRerankClient.CohereRerankException.class,
                                    failure -> Mono.just(new ModeOutcome(
                                            candidates.stream()
                                                    .map(RetrievedChunk::chunkId)
                                                    .limit(metricDepth)
                                                    .toList(),
                                            merge(hybrid.degraded(), RERANK))));
                });
    }

    private Mono<ModeOutcome> fixedBaseline(
            String question, int candidateDepth, int metricDepth) {
        Mono<Branch<io.github.isinghayush007.hybridrag.index.lucene.ChunkHit>> sparse =
                baselineLuceneIndex().search(question, candidateDepth)
                        .map(Branch::available)
                        .switchIfEmpty(Mono.just(Branch.unavailable()))
                        .onErrorResume(
                                LuceneSearchException.class,
                                failure -> Mono.just(Branch.unavailable()));
        Mono<Branch<io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit>> dense =
                embed(question)
                        .flatMap(vector -> baselineQdrantIndex().search(vector, candidateDepth))
                        .map(Branch::available)
                        .switchIfEmpty(Mono.just(Branch.unavailable()))
                        .onErrorResume(
                                EvaluationRetriever::isExpectedDenseFailure,
                                failure -> Mono.just(Branch.unavailable()));
        return Mono.zip(sparse, dense).map(tuple -> {
            Branch<io.github.isinghayush007.hybridrag.index.lucene.ChunkHit> sparseBranch =
                    tuple.getT1();
            Branch<io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit> denseBranch =
                    tuple.getT2();
            if (!sparseBranch.available() && !denseBranch.available()) {
                throw new RetrievalUnavailableException();
            }
            List<String> degraded = new ArrayList<>();
            if (!denseBranch.available()) {
                degraded.add(DENSE);
            }
            if (!sparseBranch.available()) {
                degraded.add(SPARSE);
            }
            List<String> luceneIds = sparseBranch.available()
                    ? sparseBranch.hits().stream()
                            .map(io.github.isinghayush007.hybridrag.index.lucene.ChunkHit::chunkId)
                            .toList()
                    : List.of();
            List<String> qdrantIds = denseBranch.available()
                    ? denseBranch.hits().stream()
                            .map(io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit::chunkId)
                            .toList()
                    : List.of();
            List<String> fused = fusion
                    .fuse(List.of(luceneIds, qdrantIds), RRF_K, metricDepth).stream()
                    .map(FusedChunk::chunkId)
                    .toList();
            return new ModeOutcome(fused, degraded);
        });
    }

    private Mono<float[]> embed(String query) {
        return embeddingClient.embed(List.of(query))
                .flatMap(embeddings -> embeddings.isEmpty()
                        ? Mono.error(new OpenAiEmbeddingClient.OpenAiEmbeddingException(
                                "No embedding returned for query"))
                        : Mono.just(embeddings.getFirst()));
    }

    private Mono<ExactOutcome> runExact(String question, int metricDepth) {
        long start = System.nanoTime();
        // Exact search must never be truncated to candidateDepth: use metricDepth for both the
        // exact search limit and the returned baseline size.
        Mono<RetrievalResult> exact = metricDepth <= DEFAULT_CANDIDATE_DEPTH
                ? retrievalService.retrieveDenseExact(question, metricDepth)
                : retrievalService.retrieveDenseExact(question, metricDepth, metricDepth);
        return Mono.defer(() -> exact)
                .map(result -> new ExactOutcome(
                        result.chunks().stream().map(RetrievedChunk::chunkId).toList(),
                        elapsedMs(start),
                        null))
                .switchIfEmpty(Mono.just(new ExactOutcome(List.of(), elapsedMs(start), null)))
                .onErrorResume(failure -> Mono.just(new ExactOutcome(
                        List.of(), elapsedMs(start), ErrorSanitizer.rootCauseMessage(failure))));
    }

    private Mono<ModeRetrievalResult> runMode(Supplier<Mono<ModeOutcome>> action) {
        long start = System.nanoTime();
        return Mono.defer(action)
                .map(outcome -> ModeRetrievalResult.success(
                        outcome.chunkIds(), elapsedMs(start), outcome.degraded()))
                .switchIfEmpty(Mono.just(ModeRetrievalResult.success(
                        List.of(), elapsedMs(start), List.of())))
                .onErrorResume(failure -> Mono.just(ModeRetrievalResult.failure(
                        elapsedMs(start), ErrorSanitizer.rootCauseMessage(failure))));
    }

    private ModeOutcome toOutcome(RetrievalResult result) {
        return new ModeOutcome(
                result.chunks().stream().map(RetrievedChunk::chunkId).toList(),
                result.degraded());
    }

    private static List<String> merge(List<String> degraded, String additional) {
        return java.util.stream.Stream.concat(degraded.stream(), java.util.stream.Stream.of(additional))
                .distinct()
                .toList();
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static boolean isExpectedDenseFailure(Throwable failure) {
        return failure instanceof OpenAiEmbeddingClient.OpenAiEmbeddingException
                || failure instanceof QdrantException
                || failure instanceof WebClientRequestException
                || failure instanceof DecodingException
                || failure instanceof TimeoutException;
    }

    private static void requireQuestion(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
    }

    private static void requireDepths(int candidateDepth, int metricDepth) {
        if (candidateDepth < 1) {
            throw new IllegalArgumentException("candidateDepth must be positive");
        }
        if (metricDepth < 1) {
            throw new IllegalArgumentException("metricDepth must be positive");
        }
    }

    private void validateBaselineIsolation() {
        if (properties.baselineQdrantCollection().equals(ragProperties.qdrant().collection())) {
            throw new IllegalArgumentException(
                    "Fixed baseline Qdrant collection must differ from the production collection");
        }
        Path baseline = Path.of(properties.baselineLucenePath()).toAbsolutePath().normalize();
        Path production = Path.of(luceneProperties.path()).toAbsolutePath().normalize();
        if (baseline.equals(production)) {
            throw new IllegalArgumentException(
                    "Fixed baseline Lucene path must differ from the production index path");
        }
    }

    @PreDestroy
    @Override
    public void close() {
        LuceneChunkIndex current = baselineLucene;
        if (current != null) {
            current.close();
        }
    }

    private record Branch<T>(List<T> hits, boolean available) {

        static <T> Branch<T> available(List<T> hits) {
            return new Branch<>(hits, true);
        }

        static <T> Branch<T> unavailable() {
            return new Branch<>(List.of(), false);
        }
    }

    private record ModeOutcome(List<String> chunkIds, List<String> degraded) {
    }

    private record ExactOutcome(List<String> chunkIds, long latencyMs, String error) {
    }
}