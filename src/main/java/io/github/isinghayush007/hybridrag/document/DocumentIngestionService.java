package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.diagnostics.ErrorSanitizer;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IndexManifest;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

@Service
public class DocumentIngestionService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentIngestionService.class);
    private static final int LOCK_STRIPES = 64;

    private final DocumentRepository repository;
    private final RawDocumentStore rawDocumentStore;
    private final DocumentParserRegistry parserRegistry;
    private final IndexConfig indexConfig;
    private final OpenAiEmbeddingClient embeddingClient;
    private final LuceneChunkIndex luceneIndex;
    private final QdrantChunkIndex qdrantIndex;
    private final TransactionalOperator transactionalOperator;
    private final Clock clock;
    private final Scheduler contentLockScheduler;
    private final ThreadPoolTaskExecutor ingestionExecutor;
    private final Semaphore ingestionPermits;
    private final Semaphore[] versionLocks = IntStream.range(0, LOCK_STRIPES)
            .mapToObj(index -> new Semaphore(1))
            .toArray(Semaphore[]::new);

    public DocumentIngestionService(
            DocumentRepository repository,
            RawDocumentStore rawDocumentStore,
            DocumentParserRegistry parserRegistry,
            IndexConfig indexConfig,
            OpenAiEmbeddingClient embeddingClient,
            LuceneChunkIndex luceneIndex,
            QdrantChunkIndex qdrantIndex,
            TransactionalOperator transactionalOperator,
            Clock clock,
            Scheduler contentLockScheduler,
            ThreadPoolTaskExecutor ingestionExecutor,
            RagProperties properties) {
        this.repository = repository;
        this.rawDocumentStore = rawDocumentStore;
        this.parserRegistry = parserRegistry;
        this.indexConfig = indexConfig;
        this.embeddingClient = embeddingClient;
        this.luceneIndex = luceneIndex;
        this.qdrantIndex = qdrantIndex;
        this.transactionalOperator = transactionalOperator;
        this.clock = clock;
        this.contentLockScheduler = contentLockScheduler;
        this.ingestionExecutor = ingestionExecutor;
        this.ingestionPermits = new Semaphore(properties.ingestion().maxInFlight(), true);
    }

    public boolean ingestAsync(String versionId) {
        try {
            ingestionExecutor.execute(() -> runWithPermit(versionId));
            return true;
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Ingestion queue full; version {} left for retry", versionId);
            return false;
        }
    }

    private void runWithPermit(String versionId) {
        try {
            ingestionPermits.acquire();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Interrupted waiting to ingest version {}", versionId);
            return;
        }
        try {
            ingest(versionId).subscribe(
                    null,
                    error -> {
                        ingestionPermits.release();
                        LOGGER.warn("Async ingestion failed for version {}", versionId, error);
                    },
                    ingestionPermits::release);
        } catch (RuntimeException exception) {
            ingestionPermits.release();
            LOGGER.warn("Async ingestion failed for version {}", versionId, exception);
        }
    }

    public Mono<Void> ingest(String versionId) {
        return withVersionLock(versionId, () -> repository.findVersion(versionId)
                .switchIfEmpty(Mono.error(
                        () -> new IllegalStateException("Version not found: " + versionId)))
                .flatMap(this::ingestVersion));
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
        return Mono.zip(
                        repository.findVersionSourceName(version.versionId()),
                        repository.findIndexManifest(version.indexConfigHash()))
                .switchIfEmpty(Mono.error(() -> new IllegalStateException(
                        "Version metadata missing: " + version.versionId())))
                .flatMap(tuple -> Mono.fromCallable(() -> {
                    String sourceName = tuple.getT1();
                    IndexManifest manifest = tuple.getT2();
                    if (!DocumentParserRegistry.PARSER_VERSION.equals(manifest.parserVersion())) {
                        throw new IllegalStateException(
                                "Unsupported parser version: " + manifest.parserVersion());
                    }
                    if (!DocumentChunker.STRATEGY.equals(manifest.chunkingStrategy())) {
                        throw new IllegalStateException(
                                "Unsupported chunking strategy: " + manifest.chunkingStrategy());
                    }
                    if (!indexConfig.manifest().embeddingModel().equals(manifest.embeddingModel())) {
                        throw new IllegalStateException(
                                "Unsupported embedding model: " + manifest.embeddingModel());
                    }
                    if (indexConfig.manifest().embeddingDimension() != manifest.embeddingDimension()) {
                        throw new IllegalStateException(
                                "Unsupported embedding dimensions: " + manifest.embeddingDimension());
                    }
                    if (!indexConfig.manifest().qdrantCollection().equals(manifest.qdrantCollection())) {
                        throw new IllegalStateException(
                                "Unsupported Qdrant collection: " + manifest.qdrantCollection());
                    }
                    DocumentChunker chunker = new DocumentChunker(
                            new ChunkingConfig(manifest.maxTokens(), manifest.overlapTokens()), clock);
                    ParsedDocument parsed = parserRegistry.parse(
                            sourceName, null, content, document.sourceUri());
                    List<DocumentChunk> chunks = chunker.chunk(parsed, new ChunkContext(
                            version.documentId(),
                            version.versionId(),
                            document.sourceUri(),
                            version.indexConfigHash()));
                    if (chunks.isEmpty()) {
                        throw new IllegalStateException("No chunks produced");
                    }
                    return chunks;
                }).subscribeOn(Schedulers.boundedElastic()));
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
                        .then(repository.activateVersion(
                                version.documentId(),
                                version.versionId(),
                                version.contentSha256(),
                                now))
                        .then(repository.completeIngestionRun(
                                version.versionId(), DocumentService.READY, null, null, now)));
    }

    private Mono<Void> failVersion(VersionRecord version, Throwable error) {
        String errorCode = error.getClass().getSimpleName();
        String errorMessage = ErrorSanitizer.rootCauseMessage(error);
        LOGGER.warn("Ingestion failed for version {}: {}", version.versionId(), errorMessage);
        Instant now = clock.instant();
        return cleanupVersionIndexes(version)
                .then(transactionalOperator.transactional(
                        repository.markVersionFailed(version.versionId(), errorCode, errorMessage)
                                .then(repository.completeIngestionRun(
                                        version.versionId(),
                                        DocumentService.FAILED,
                                        errorCode,
                                        errorMessage,
                                        now))))
                .onErrorResume(failure -> {
                    LOGGER.warn("Unable to record ingestion failure for version {}",
                            version.versionId(), failure);
                    return Mono.empty();
                });
    }

    private Mono<Void> cleanupVersionIndexes(VersionRecord version) {
        return repository.findById(version.documentId())
                .filter(document -> !version.versionId().equals(document.activeVersionId()))
                .flatMap(document -> Mono.when(
                        luceneIndex.deleteByVersion(version.versionId())
                                .onErrorResume(cleanupFailure -> {
                                    LOGGER.warn("Unable to clean Lucene entries for version {}",
                                            version.versionId(), cleanupFailure);
                                    return Mono.empty();
                                }),
                        qdrantIndex.deleteByVersion(version.versionId())
                                .onErrorResume(cleanupFailure -> {
                                    LOGGER.warn("Unable to clean Qdrant entries for version {}",
                                            version.versionId(), cleanupFailure);
                                    return Mono.empty();
                                })))
                .then();
    }

    private <T> Mono<T> withVersionLock(String versionId, Supplier<Mono<T>> action) {
        // ponytail: in-JVM striped lock; use PostgreSQL advisory locks before running replicas.
        Semaphore semaphore = versionLocks[Math.floorMod(versionId.hashCode(), versionLocks.length)];
        return Mono.using(
                        () -> acquire(semaphore),
                        acquired -> Mono.defer(action),
                        Semaphore::release)
                .subscribeOn(contentLockScheduler);
    }

    private static Semaphore acquire(Semaphore semaphore) {
        try {
            semaphore.acquire();
            return semaphore;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while acquiring version lock", exception);
        }
    }
}