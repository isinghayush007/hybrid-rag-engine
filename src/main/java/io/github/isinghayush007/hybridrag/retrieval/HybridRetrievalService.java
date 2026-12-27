package io.github.isinghayush007.hybridrag.retrieval;

import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneSearchException;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.core.codec.DecodingException;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

@Service
public class HybridRetrievalService {

    private static final int RETRIEVER_LIMIT = 20;
    private static final int RRF_K = 60;
    private static final String DENSE = "dense";
    private static final String SPARSE = "sparse";

    private final OpenAiEmbeddingClient embeddingClient;
    private final LuceneChunkIndex luceneIndex;
    private final QdrantChunkIndex qdrantIndex;
    private final DocumentRepository documentRepository;
    private final IndexConfig indexConfig;
    private final ReciprocalRankFusion fusion;

    public HybridRetrievalService(
            OpenAiEmbeddingClient embeddingClient,
            LuceneChunkIndex luceneIndex,
            QdrantChunkIndex qdrantIndex,
            DocumentRepository documentRepository,
            IndexConfig indexConfig,
            ReciprocalRankFusion fusion) {
        this.embeddingClient = embeddingClient;
        this.luceneIndex = luceneIndex;
        this.qdrantIndex = qdrantIndex;
        this.documentRepository = documentRepository;
        this.indexConfig = indexConfig;
        this.fusion = fusion;
    }

    public Mono<RetrievalResult> retrieve(String query, int limit) {
        if (query == null || query.isBlank()) {
            return Mono.just(new RetrievalResult(List.of(), List.of()));
        }
        if (limit < 1) {
            throw new IllegalArgumentException("Retrieval limit must be positive");
        }
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> versionIds.isEmpty()
                        ? Mono.just(new RetrievalResult(List.of(), List.of()))
                        : search(query, versionIds, limit, RETRIEVER_LIMIT));
    }

    /** BM25-only evaluation mode: never embeds the query and never calls Qdrant. */
    public Mono<RetrievalResult> retrieveBm25(String query, int limit) {
        return retrieveBm25(query, limit, RETRIEVER_LIMIT);
    }

    /** BM25-only evaluation mode with an explicit candidate depth. */
    public Mono<RetrievalResult> retrieveBm25(String query, int limit, int candidateDepth) {
        if (query == null || query.isBlank()) {
            return Mono.just(new RetrievalResult(List.of(), List.of()));
        }
        requirePositive(limit, candidateDepth);
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> versionIds.isEmpty()
                        ? Mono.just(new RetrievalResult(List.of(), List.of()))
                        : singleBranch(
                                sparse(query, versionIds, candidateDepth),
                                limit,
                                this::fromLuceneScored));
    }

    /** Dense-only evaluation mode: never calls Lucene. */
    public Mono<RetrievalResult> retrieveDense(String query, int limit) {
        return retrieveDense(query, limit, RETRIEVER_LIMIT);
    }

    /** Dense-only evaluation mode with an explicit candidate depth. */
    public Mono<RetrievalResult> retrieveDense(String query, int limit, int candidateDepth) {
        if (query == null || query.isBlank()) {
            return Mono.just(new RetrievalResult(List.of(), List.of()));
        }
        requirePositive(limit, candidateDepth);
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> versionIds.isEmpty()
                        ? Mono.just(new RetrievalResult(List.of(), List.of()))
                        : singleBranch(
                                dense(query, versionIds, candidateDepth),
                                limit,
                                this::fromQdrantScored));
    }

    /** Hybrid RRF evaluation mode. Equivalent to {@link #retrieve(String, int)}. */
    public Mono<RetrievalResult> retrieveHybridRrf(String query, int limit) {
        return retrieve(query, limit);
    }

    /** Hybrid RRF evaluation mode with an explicit candidate depth. */
    public Mono<RetrievalResult> retrieveHybridRrf(String query, int limit, int candidateDepth) {
        if (query == null || query.isBlank()) {
            return Mono.just(new RetrievalResult(List.of(), List.of()));
        }
        requirePositive(limit, candidateDepth);
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> versionIds.isEmpty()
                        ? Mono.just(new RetrievalResult(List.of(), List.of()))
                        : search(query, versionIds, limit, candidateDepth));
    }

    /**
     * Exact dense search used as the HNSW recall baseline. It never calls Lucene and propagates
     * failures so the evaluation runner can report them separately.
     */
    public Mono<RetrievalResult> retrieveDenseExact(String query, int limit) {
        return retrieveDenseExact(query, limit, RETRIEVER_LIMIT);
    }

    public Mono<RetrievalResult> retrieveDenseExact(String query, int limit, int candidateDepth) {
        if (query == null || query.isBlank()) {
            return Mono.just(new RetrievalResult(List.of(), List.of()));
        }
        requirePositive(limit, candidateDepth);
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> {
                    if (versionIds.isEmpty()) {
                        return Mono.just(new RetrievalResult(List.of(), List.of()));
                    }
                    return embed(query)
                            .flatMap(vector -> qdrantIndex.searchExact(vector, candidateDepth, versionIds))
                            .map(hits -> new RetrievalResult(
                                    hits.stream().limit(limit).map(this::fromQdrantScored).toList(),
                                    List.of()));
                });
    }

    private static void requirePositive(int limit, int candidateDepth) {
        if (limit < 1) {
            throw new IllegalArgumentException("Retrieval limit must be positive");
        }
        if (candidateDepth < 1) {
            throw new IllegalArgumentException("Retrieval candidate depth must be positive");
        }
    }

    private <T> Mono<RetrievalResult> singleBranch(
            Mono<Branch<T>> branchMono, int limit, Function<T, RetrievedChunk> mapper) {
        return branchMono.map(branch -> {
            if (!branch.available()) {
                throw new RetrievalUnavailableException();
            }
            return new RetrievalResult(
                    branch.hits().stream().limit(limit).map(mapper).toList(), List.of());
        });
    }

    private Mono<float[]> embed(String query) {
        return embeddingClient.embed(List.of(query))
                .flatMap(embeddings -> embeddings.isEmpty()
                        ? Mono.error(new OpenAiEmbeddingClient.OpenAiEmbeddingException(
                                "No embedding returned for query"))
                        : Mono.just(embeddings.getFirst()));
    }

    private Mono<RetrievalResult> search(
            String query, List<String> versionIds, int limit, int candidateDepth) {
        return Mono.zip(
                        sparse(query, versionIds, candidateDepth),
                        dense(query, versionIds, candidateDepth))
                .map(results -> combine(results.getT1(), results.getT2(), limit));
    }

    private Mono<Branch<io.github.isinghayush007.hybridrag.index.lucene.ChunkHit>> sparse(
            String query, List<String> versionIds, int candidateDepth) {
        return luceneIndex.search(query, candidateDepth, versionIds)
                .map(Branch::available)
                .switchIfEmpty(Mono.just(Branch.unavailable()))
                .onErrorResume(
                        LuceneSearchException.class, failure -> Mono.just(Branch.unavailable()));
    }

    private Mono<Branch<io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit>> dense(
            String query, List<String> versionIds, int candidateDepth) {
        return embed(query)
                .flatMap(vector -> qdrantIndex.search(vector, candidateDepth, versionIds))
                .map(Branch::available)
                .switchIfEmpty(Mono.just(Branch.unavailable()))
                .onErrorResume(
                        HybridRetrievalService::isExpectedDenseFailure,
                        failure -> Mono.just(Branch.unavailable()));
    }

    private static boolean isExpectedDenseFailure(Throwable failure) {
        return failure instanceof OpenAiEmbeddingClient.OpenAiEmbeddingException
                || failure instanceof QdrantException
                || failure instanceof WebClientRequestException
                || failure instanceof DecodingException
                || failure instanceof TimeoutException;
    }

    private RetrievalResult combine(
            Branch<io.github.isinghayush007.hybridrag.index.lucene.ChunkHit> sparse,
            Branch<io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit> dense,
            int limit) {
        if (!sparse.available() && !dense.available()) {
            throw new RetrievalUnavailableException();
        }
        List<String> degraded = new ArrayList<>();
        if (!dense.available()) {
            degraded.add(DENSE);
        }
        if (!sparse.available()) {
            degraded.add(SPARSE);
        }
        return new RetrievalResult(
                fuse(
                        sparse.available() ? sparse.hits() : List.of(),
                        dense.available() ? dense.hits() : List.of(),
                        limit),
                degraded);
    }

    private record Branch<T>(List<T> hits, boolean available) {

        static <T> Branch<T> available(List<T> hits) {
            return new Branch<>(hits, true);
        }

        static <T> Branch<T> unavailable() {
            return new Branch<>(List.of(), false);
        }
    }

    private List<RetrievedChunk> fuse(
            List<io.github.isinghayush007.hybridrag.index.lucene.ChunkHit> luceneHits,
            List<io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit> qdrantHits,
            int limit) {
        Map<String, RetrievedChunk> byId = Stream.concat(
                        luceneHits.stream().map(this::fromLucene),
                        qdrantHits.stream().map(this::fromQdrant))
                .collect(Collectors.toMap(
                        RetrievedChunk::chunkId, Function.identity(), (first, second) -> first));
        List<String> luceneIds = luceneHits.stream()
                .map(io.github.isinghayush007.hybridrag.index.lucene.ChunkHit::chunkId)
                .toList();
        List<String> qdrantIds = qdrantHits.stream()
                .map(io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit::chunkId)
                .toList();
        return fusion.fuse(List.of(luceneIds, qdrantIds), RRF_K, limit).stream()
                .filter(fused -> byId.containsKey(fused.chunkId()))
                .map(fused -> byId.get(fused.chunkId()).withScore(fused.score()))
                .toList();
    }

    private RetrievedChunk fromLucene(io.github.isinghayush007.hybridrag.index.lucene.ChunkHit hit) {
        return new RetrievedChunk(
                hit.chunkId(),
                hit.documentId(),
                hit.versionId(),
                hit.text(),
                0.0,
                hit.sourceUri(),
                hit.headingPath(),
                hit.pageNumber());
    }

    private RetrievedChunk fromQdrant(io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit hit) {
        return new RetrievedChunk(
                hit.chunkId(),
                hit.documentId(),
                hit.versionId(),
                hit.text(),
                0.0,
                hit.sourceUri(),
                hit.headingPath(),
                hit.pageNumber());
    }

    private RetrievedChunk fromLuceneScored(
            io.github.isinghayush007.hybridrag.index.lucene.ChunkHit hit) {
        return new RetrievedChunk(
                hit.chunkId(),
                hit.documentId(),
                hit.versionId(),
                hit.text(),
                hit.score(),
                hit.sourceUri(),
                hit.headingPath(),
                hit.pageNumber());
    }

    private RetrievedChunk fromQdrantScored(
            io.github.isinghayush007.hybridrag.index.qdrant.ChunkHit hit) {
        return new RetrievedChunk(
                hit.chunkId(),
                hit.documentId(),
                hit.versionId(),
                hit.text(),
                hit.score(),
                hit.sourceUri(),
                hit.headingPath(),
                hit.pageNumber());
    }
}