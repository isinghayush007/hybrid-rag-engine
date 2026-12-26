package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionView;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

@Service
public class DocumentService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentService.class);
    private static final int LOCK_STRIPES = 64;

    static final String INDEXING = "INDEXING";
    static final String READY = "READY";
    static final String FAILED = "FAILED";
    static final String QUEUED = "QUEUED";

    private final DocumentRepository repository;
    private final RawDocumentStore rawDocumentStore;
    private final DocumentParserRegistry parserRegistry;
    private final IndexConfig indexConfig;
    private final Clock clock;
    private final TransactionalOperator transactionalOperator;
    private final Scheduler contentLockScheduler;
    private final LuceneChunkIndex luceneIndex;
    private final QdrantChunkIndex qdrantIndex;
    private final Semaphore[] contentLocks = IntStream.range(0, LOCK_STRIPES)
            .mapToObj(index -> new Semaphore(1))
            .toArray(Semaphore[]::new);

    public DocumentService(DocumentRepository repository, RawDocumentStore rawDocumentStore,
                           DocumentParserRegistry parserRegistry, IndexConfig indexConfig, Clock clock,
                           TransactionalOperator transactionalOperator, Scheduler contentLockScheduler,
                           LuceneChunkIndex luceneIndex, QdrantChunkIndex qdrantIndex) {
        this.repository = repository;
        this.rawDocumentStore = rawDocumentStore;
        this.parserRegistry = parserRegistry;
        this.indexConfig = indexConfig;
        this.clock = clock;
        this.transactionalOperator = transactionalOperator;
        this.contentLockScheduler = contentLockScheduler;
        this.luceneIndex = luceneIndex;
        this.qdrantIndex = qdrantIndex;
    }

    public Mono<RegistrationResult> register(String fileName, String contentType, byte[] content,
                                             String requestedSourceUri) {
        return Mono.fromCallable(() -> prepare(fileName, content, requestedSourceUri))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(this::persist);
    }

    @Transactional(readOnly = true)
    public Flux<DocumentView> list() {
        return repository.findAll().map(this::toView);
    }

    @Transactional(readOnly = true)
    public Mono<DocumentView> get(String documentId) {
        return repository.findById(documentId)
                .switchIfEmpty(Mono.error(() -> new DocumentNotFoundException(documentId)))
                .flatMap(document -> repository.findVersions(documentId)
                        .map(this::toVersionView)
                        .collectList()
                        .map(versions -> toView(document, versions)));
    }

    private PreparedRegistration prepare(String fileName, byte[] content, String requestedSourceUri) {
        if (content == null || content.length == 0) {
            throw new InvalidDocumentException("EMPTY_DOCUMENT", "The uploaded document is empty");
        }
        String sourceName = safeFileName(fileName);
        if (!parserRegistry.supports(sourceName, null)) {
            throw new UnsupportedDocumentException(
                    "UNSUPPORTED_DOCUMENT_TYPE", "Only Markdown, HTML, and PDF documents are supported");
        }
        String sourceUri = requestedSourceUri == null || requestedSourceUri.isBlank()
                ? "upload://" + sourceName
                : requestedSourceUri.trim();
        String contentHash = Hashing.sha256(content);
        String documentId = stableId("document|" + sourceUri);
        String versionId = stableId(documentId + "|" + contentHash + "|" + indexConfig.hash());
        return new PreparedRegistration(
                documentId, versionId, sourceUri, sourceName, contentHash, content, clock.instant());
    }

    public Mono<Void> delete(String documentId) {
        return repository.findContentHashes(documentId)
                .collectList()
                .flatMap(hashes -> transactionalOperator.transactional(
                                repository.clearActiveVersion(documentId)
                                        .then(repository.deleteIngestionRuns(documentId))
                                        .then(repository.deleteVersions(documentId))
                                        .then(repository.deleteDocument(documentId)))
                        .then(deleteIndexes(documentId))
                        .then(deleteUnreferencedFiles(hashes)));
    }

    private Mono<Void> deleteIndexes(String documentId) {
        return Mono.when(
                        luceneIndex.deleteByDocument(documentId)
                                .onErrorResume(error -> {
                                    LOGGER.warn("Unable to delete Lucene entries for {}", documentId, error);
                                    return Mono.empty();
                                }),
                        qdrantIndex.deleteByDocument(documentId)
                                .onErrorResume(error -> {
                                    LOGGER.warn("Unable to delete Qdrant entries for {}", documentId, error);
                                    return Mono.empty();
                                }))
                .then();
    }

    private Mono<Void> deleteUnreferencedFiles(List<String> hashes) {
        return Flux.fromIterable(hashes)
                .flatMap(this::deleteIfUnreferenced)
                .then();
    }

    private Mono<Void> deleteIfUnreferenced(String contentSha256) {
        return withContentLock(contentSha256, () -> repository.isContentReferenced(contentSha256)
                .filter(referenced -> !referenced)
                .flatMap(unreferenced -> rawDocumentStore.delete(contentSha256))
                .onErrorResume(exception -> {
                    LOGGER.warn("Unable to delete raw document {}", contentSha256, exception);
                    return Mono.empty();
                })
                .then());
    }

    private Mono<RegistrationResult> persist(PreparedRegistration registration) {
        // The DB transaction commits before the raw file is durable. A failed store returns an
        // error; retrying finds the existing version and re-stores the file. Ingestion workers
        // must only start work for a successful registration, or verify the raw file exists.
        return withContentLock(registration.contentHash(), () ->
                transactionalOperator.transactional(writeVersion(registration))
                        .flatMap(result -> rawDocumentStore.store(
                                        registration.contentHash(), registration.content())
                                .thenReturn(result)));
    }

    private <T> Mono<T> withContentLock(String contentSha256, Supplier<Mono<T>> action) {
        // ponytail: in-JVM striped lock; use PostgreSQL advisory locks before running replicas.
        // Lock waits use a dedicated scheduler so blocked waiters cannot starve file I/O.
        Semaphore semaphore = contentLocks[Math.floorMod(contentSha256.hashCode(), contentLocks.length)];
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
            throw new IllegalStateException("Interrupted while acquiring content lock", exception);
        }
    }

    private Mono<RegistrationResult> writeVersion(PreparedRegistration registration) {
        return repository.insertManifest(indexConfig.manifest())
                .then(repository.findVersion(registration.versionId()))
                .flatMap(existing -> repository.updateDocumentContent(
                                registration.documentId(), registration.sourceName(),
                                registration.contentHash(), registration.now())
                        .thenReturn(new RegistrationResult(
                                new IngestionResponse(
                                        registration.documentId(),
                                        registration.versionId(),
                                        existing.status()),
                                false)))
                .switchIfEmpty(Mono.defer(() -> createVersion(registration)));
    }

    private Mono<RegistrationResult> createVersion(PreparedRegistration registration) {
        Mono<Void> documentWrite = repository.findBySourceUri(registration.sourceUri())
                .flatMap(existing -> repository.updateDocumentContent(
                                registration.documentId(), registration.sourceName(),
                                registration.contentHash(), registration.now())
                        .thenReturn(true))
                .defaultIfEmpty(false)
                .flatMap(exists -> exists
                        ? Mono.empty()
                        : repository.insertDocument(new DocumentRecord(
                                registration.documentId(),
                                registration.sourceUri(),
                                registration.sourceName(),
                                registration.contentHash(),
                                null,
                                null,
                                null,
                                null,
                                registration.now(),
                                registration.now())));
        return documentWrite
                .then(repository.insertVersion(new VersionRecord(
                        registration.versionId(),
                        registration.documentId(),
                        registration.contentHash(),
                        INDEXING,
                        null,
                        null,
                        null,
                        indexConfig.hash(),
                        registration.now(),
                        null), registration.sourceName()))
                .then(repository.insertIngestionRun(
                        UUID.randomUUID().toString(),
                        registration.versionId(),
                        QUEUED,
                        registration.now()))
                .thenReturn(new RegistrationResult(
                        new IngestionResponse(
                                registration.documentId(), registration.versionId(), INDEXING),
                        true));
    }

    private DocumentView toView(DocumentRecord document) {
        return toView(document, List.of());
    }

    private DocumentView toView(DocumentRecord document, List<VersionView> versions) {
        String status = document.status() == null ? INDEXING : document.status();
        return new DocumentView(
                document.documentId(),
                document.sourceUri(),
                document.sourceName(),
                document.activeVersionId(),
                status,
                document.chunkCount(),
                document.indexConfigHash(),
                document.createdAt(),
                document.updatedAt(),
                versions);
    }

    private VersionView toVersionView(VersionRecord version) {
        return new VersionView(
                version.versionId(),
                version.status(),
                version.contentSha256(),
                version.chunkCount(),
                version.errorCode(),
                version.errorMessage(),
                version.indexConfigHash(),
                version.createdAt(),
                version.readyAt());
    }

    private static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String safeFileName(String fileName) {
        String normalized = fileName == null ? "document" : fileName.replace('\\', '/');
        normalized = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (normalized.isBlank()) {
            return "document";
        }
        return normalized.length() <= 255 ? normalized : normalized.substring(normalized.length() - 255);
    }

    private record PreparedRegistration(
            String documentId,
            String versionId,
            String sourceUri,
            String sourceName,
            String contentHash,
            byte[] content,
            Instant now) {
    }
}