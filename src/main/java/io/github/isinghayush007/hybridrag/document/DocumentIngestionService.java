package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.diagnostics.ErrorSanitizer;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class DocumentIngestionService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentIngestionService.class);

    private final DocumentRepository repository;
    private final RawDocumentStore rawDocumentStore;
    private final DocumentParserRegistry parserRegistry;
    private final DocumentChunker chunker;
    private final OpenAiEmbeddingClient embeddingClient;
    private final LuceneChunkIndex luceneIndex;
    private final QdrantChunkIndex qdrantIndex;
    private final TransactionalOperator transactionalOperator;
    private final Clock clock;

    public DocumentIngestionService(
            DocumentRepository repository,
            RawDocumentStore rawDocumentStore,
            DocumentParserRegistry parserRegistry,
            DocumentChunker chunker,
            OpenAiEmbeddingClient embeddingClient,
            LuceneChunkIndex luceneIndex,
            QdrantChunkIndex qdrantIndex,
            TransactionalOperator transactionalOperator,
            Clock clock) {
        this.repository = repository;
        this.rawDocumentStore = rawDocumentStore;
        this.parserRegistry = parserRegistry;
        this.chunker = chunker;
        this.embeddingClient = embeddingClient;
        this.luceneIndex = luceneIndex;
        this.qdrantIndex = qdrantIndex;
        this.transactionalOperator = transactionalOperator;
        this.clock = clock;
    }

    public Mono<Void> ingest(String versionId) {
        return repository.findVersion(versionId)
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("Version not found: " + versionId)))
                .flatMap(this::ingestVersion);
    }

    private Mono<Void> ingestVersion(VersionRecord version) {
        if (DocumentService.READY.equals(version.status())) {
            return Mono.empty();
        }
        return repository.findById(version.documentId())
                .switchIfEmpty(Mono.error(
                        () -> new DocumentNotFoundException(version.documentId())))
                .flatMap(document -> rawDocumentStore.load(version.contentSha256())
                        .flatMap(content -> parseAndChunk(document, version, content))
                        .flatMap(chunks -> embedAndIndex(chunks)
                                .then(activate(version, chunks.size())))
                        .onErrorResume(error -> failVersion(version, error)));
    }

    private Mono<List<DocumentChunk>> parseAndChunk(
            DocumentRecord document, VersionRecord version, byte[] content) {
        return Mono.fromCallable(() -> {
                    ParsedDocument parsed = parserRegistry.parse(
                            document.sourceName(), null, content, document.sourceUri());
                    List<DocumentChunk> chunks = chunker.chunk(parsed, new ChunkContext(
                            version.documentId(),
                            version.versionId(),
                            document.sourceUri(),
                            version.indexConfigHash()));
                    if (chunks.isEmpty()) {
                        throw new IllegalStateException("No chunks produced");
                    }
                    return chunks;
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<Void> embedAndIndex(List<DocumentChunk> chunks) {
        List<String> texts = chunks.stream()
                .map(DocumentChunk::text)
                .toList();
        return embeddingClient.embed(texts)
                .flatMap(embeddings -> {
                    if (embeddings.size() != chunks.size()) {
                        return Mono.error(new IllegalStateException(
                                "Embedding count " + embeddings.size()
                                        + " does not match chunk count " + chunks.size()));
                    }
                    String versionId = chunks.getFirst().versionId();
                    return Mono.when(
                            luceneIndex.deleteByVersion(versionId)
                                    .then(luceneIndex.indexChunks(chunks)),
                            qdrantIndex.ensureCollection()
                                    .then(qdrantIndex.deleteByVersion(versionId))
                                    .then(qdrantIndex.upsert(chunks, embeddings)));
                });
    }

    private Mono<Void> activate(VersionRecord version, int chunkCount) {
        Instant now = clock.instant();
        return transactionalOperator.transactional(
                repository.markVersionReady(version.versionId(), chunkCount, now)
                        .then(repository.activateVersion(version.documentId(), version.versionId(), now))
                        .then(repository.completeIngestionRun(
                                version.versionId(), DocumentService.READY, null, null, now)));
    }

    private Mono<Void> failVersion(VersionRecord version, Throwable error) {
        String errorCode = error.getClass().getSimpleName();
        String errorMessage = ErrorSanitizer.rootCauseMessage(error);
        LOGGER.warn("Ingestion failed for version {}: {}", version.versionId(), errorMessage);
        Instant now = clock.instant();
        return transactionalOperator.transactional(
                        repository.markVersionFailed(version.versionId(), errorCode, errorMessage)
                                .then(repository.completeIngestionRun(
                                        version.versionId(),
                                        DocumentService.FAILED,
                                        errorCode,
                                        errorMessage,
                                        now)))
                .onErrorResume(failure -> {
                    LOGGER.warn("Unable to record ingestion failure for version {}",
                            version.versionId(), failure);
                    return Mono.empty();
                });
    }
}