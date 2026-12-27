package io.github.isinghayush007.hybridrag.retrieval;

import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
public class HybridRetrievalService {

    private static final int RETRIEVER_LIMIT = 20;
    private static final int RRF_K = 60;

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

    public Mono<List<RetrievedChunk>> retrieve(String query, int limit) {
        if (query == null || query.isBlank()) {
            return Mono.just(List.of());
        }
        if (limit < 1) {
            throw new IllegalArgumentException("Retrieval limit must be positive");
        }
        return documentRepository.findActiveVersionIds(indexConfig.hash())
                .collectList()
                .flatMap(versionIds -> versionIds.isEmpty()
                        ? Mono.just(List.of())
                        : embed(query).flatMap(vector -> search(query, vector, versionIds, limit)));
    }

    private Mono<float[]> embed(String query) {
        return embeddingClient.embed(List.of(query))
                .flatMap(embeddings -> embeddings.isEmpty()
                        ? Mono.error(new IllegalStateException("No embedding returned for query"))
                        : Mono.just(embeddings.getFirst()));
    }

    private Mono<List<RetrievedChunk>> search(
            String query, float[] vector, List<String> versionIds, int limit) {
        return Mono.zip(
                        luceneIndex.search(query, RETRIEVER_LIMIT, versionIds),
                        qdrantIndex.search(vector, RETRIEVER_LIMIT, versionIds))
                .map(results -> fuse(results.getT1(), results.getT2(), limit));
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
}