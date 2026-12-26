package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionView;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class DocumentService {

    static final String INDEXING = "INDEXING";
    static final String READY = "READY";
    static final String FAILED = "FAILED";
    static final String QUEUED = "QUEUED";

    private final DocumentRepository repository;
    private final RawDocumentStore rawDocumentStore;
    private final DocumentParserRegistry parserRegistry;
    private final IndexConfig indexConfig;
    private final Clock clock;

    public DocumentService(DocumentRepository repository, RawDocumentStore rawDocumentStore,
                           DocumentParserRegistry parserRegistry, IndexConfig indexConfig, Clock clock) {
        this.repository = repository;
        this.rawDocumentStore = rawDocumentStore;
        this.parserRegistry = parserRegistry;
        this.indexConfig = indexConfig;
        this.clock = clock;
    }

    @Transactional
    public Mono<RegistrationResult> register(String fileName, String contentType, byte[] content,
                                             String requestedSourceUri) {
        return Mono.defer(() -> {
            if (content == null || content.length == 0) {
                throw new InvalidDocumentException("EMPTY_DOCUMENT", "The uploaded document is empty");
            }
            String sourceName = safeFileName(fileName);
            if (!parserRegistry.supports(sourceName, contentType)) {
                throw new UnsupportedDocumentException(
                        "UNSUPPORTED_DOCUMENT_TYPE", "Only Markdown, HTML, and PDF documents are supported");
            }
            String sourceUri = requestedSourceUri == null || requestedSourceUri.isBlank()
                    ? "upload://" + sourceName
                    : requestedSourceUri.trim();
            String contentHash = Hashing.sha256(content);
            String documentId = stableId("document|" + sourceUri);
            String versionId = stableId(documentId + "|" + contentHash + "|" + indexConfig.hash());
            Instant now = clock.instant();

            return rawDocumentStore.store(contentHash, content)
                    .then(repository.insertManifest(indexConfig.manifest()))
                    .then(repository.findVersion(versionId))
                    .flatMap(existing -> Mono.just(new RegistrationResult(
                            new IngestionResponse(documentId, versionId, existing.status()), false)))
                    .switchIfEmpty(Mono.defer(() -> createVersion(
                            documentId, versionId, sourceUri, sourceName, contentHash, now)));
        });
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

    private Mono<RegistrationResult> createVersion(String documentId, String versionId,
                                                    String sourceUri, String sourceName,
                                                    String contentHash, Instant now) {
        Mono<Void> documentWrite = repository.findBySourceUri(sourceUri)
                .flatMap(existing -> repository.updateDocumentContent(
                                documentId, sourceName, contentHash, now)
                        .thenReturn(true))
                .defaultIfEmpty(false)
                .flatMap(exists -> exists
                        ? Mono.empty()
                        : repository.insertDocument(new DocumentRecord(
                                documentId, sourceUri, sourceName, contentHash,
                                null, null, null, null, now, now)));
        return documentWrite
                .then(repository.insertVersion(new VersionRecord(
                        versionId, documentId, contentHash, INDEXING, null, null, null,
                        indexConfig.hash(), now, null)))
                .then(repository.insertIngestionRun(
                        UUID.randomUUID().toString(), versionId, QUEUED, now))
                .thenReturn(new RegistrationResult(
                        new IngestionResponse(documentId, versionId, INDEXING), true));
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
}