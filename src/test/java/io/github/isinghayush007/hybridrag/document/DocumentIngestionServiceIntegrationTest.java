package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentModels;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DocumentIngestionServiceIntegrationTest extends PostgresIntegrationTestBase {

    @TempDir
    static Path storage;

    @MockitoBean
    private OpenAiEmbeddingClient embeddingClient;

    @MockitoBean
    private LuceneChunkIndex luceneIndex;

    @MockitoBean
    private QdrantChunkIndex qdrantIndex;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private DocumentIngestionService ingestionService;

    @Autowired
    private DocumentRepository repository;

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("rag.storage.path", () -> storage.toString());
    }

    @BeforeEach
    void prepare() {
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return Mono.just(texts.stream()
                    .map(text -> new float[1536])
                    .toList());
        });
        when(luceneIndex.indexChunks(anyList())).thenReturn(Mono.empty());
        when(luceneIndex.deleteByVersion(anyString())).thenReturn(Mono.empty());
        when(qdrantIndex.ensureCollection()).thenReturn(Mono.empty());
        when(qdrantIndex.upsert(anyList(), anyList())).thenReturn(Mono.empty());
        when(qdrantIndex.deleteByVersion(anyString())).thenReturn(Mono.empty());
        execute("UPDATE documents SET active_version_id = NULL")
                .then(execute("DELETE FROM ingestion_runs"))
                .then(execute("DELETE FROM document_versions"))
                .then(execute("DELETE FROM documents"))
                .then(execute("DELETE FROM index_manifests"))
                .block();
    }

    @Test
    void ingestsChunksAndActivatesVersion() {
        RegistrationResult registration = register("# Guide\nVirtual threads.\n\n## Install\nUse Java 21.");
        String versionId = registration.response().versionId();

        StepVerifier.create(ingestionService.ingest(versionId)).verifyComplete();

        VersionRecord version = repository.findVersion(versionId).block();
        assertThat(version).isNotNull();
        assertThat(version.status()).isEqualTo(DocumentService.READY);
        assertThat(version.chunkCount()).isGreaterThan(0);
        assertThat(version.readyAt()).isNotNull();
        assertThat(version.errorCode()).isNull();

        DocumentRecord document = repository.findById(registration.response().documentId()).block();
        assertThat(document).isNotNull();
        assertThat(document.activeVersionId()).isEqualTo(versionId);
        assertThat(document.status()).isEqualTo(DocumentService.READY);

        verify(luceneIndex).deleteByVersion(versionId);
        verify(luceneIndex).indexChunks(anyList());
        verify(qdrantIndex).deleteByVersion(versionId);
        verify(qdrantIndex).upsert(anyList(), anyList());
    }

    @Test
    void marksVersionFailedWhenEmbeddingFails() {
        when(embeddingClient.embed(anyList()))
                .thenReturn(Mono.error(new IllegalStateException("boom")));
        RegistrationResult registration = register("# Guide\nContent.");
        String versionId = registration.response().versionId();

        StepVerifier.create(ingestionService.ingest(versionId)).verifyComplete();

        VersionRecord version = repository.findVersion(versionId).block();
        assertThat(version).isNotNull();
        assertThat(version.status()).isEqualTo(DocumentService.FAILED);
        assertThat(version.errorMessage()).contains("boom");

        DocumentRecord document = repository.findById(registration.response().documentId()).block();
        assertThat(document).isNotNull();
        assertThat(document.activeVersionId()).isNull();
        verify(luceneIndex).deleteByVersion(versionId);
        verify(qdrantIndex).deleteByVersion(versionId);
    }

    @Test
    void doesNotActivateOlderVersionAfterNewerIsActive() {
        byte[] first = "# Guide\nFirst.".getBytes(StandardCharsets.UTF_8);
        byte[] second = "# Guide\nSecond.".getBytes(StandardCharsets.UTF_8);
        RegistrationResult versionA = documentService.register(
                "guide.md", "text/markdown", first, "test://guide").block();
        RegistrationResult versionB = documentService.register(
                "guide.md", "text/markdown", second, "test://guide").block();

        ingestionService.ingest(versionB.response().versionId()).block();
        ingestionService.ingest(versionA.response().versionId()).block();

        DocumentRecord document = repository.findById(versionA.response().documentId()).block();
        assertThat(document).isNotNull();
        assertThat(document.activeVersionId()).isEqualTo(versionB.response().versionId());
        assertThat(repository.findVersion(versionA.response().versionId()).block().status())
                .isEqualTo(DocumentService.READY);
    }

    @Test
    void keepsSourceNameFromRegistrationTime() {
        RegistrationResult registration = documentService.register(
                        "guide.md",
                        "text/markdown",
                        "# Guide\nContent.".getBytes(StandardCharsets.UTF_8),
                        "test://guide")
                .block();
        documentService.register(
                        "guide.pdf",
                        "application/pdf",
                        new byte[] {1, 2, 3},
                        "test://guide")
                .block();

        assertThat(repository.findVersionSourceName(registration.response().versionId()).block())
                .isEqualTo("guide.md");
    }

    @Test
    void skipsAlreadyReadyVersion() {
        RegistrationResult registration = register("# Guide\nContent.");
        String versionId = registration.response().versionId();

        ingestionService.ingest(versionId).block();
        ingestionService.ingest(versionId).block();

        verify(embeddingClient, times(1)).embed(anyList());
    }

    @Test
    void doesNotActivateOlderConfigVersionOfSameContent() {
        byte[] content = "# Guide\nSame content.".getBytes(StandardCharsets.UTF_8);
        RegistrationResult original = documentService.register(
                        "guide.md", "text/markdown", content, "test://guide")
                .block();
        String documentId = original.response().documentId();
        String contentHash = Hashing.sha256(content);

        repository.insertManifest(new DocumentModels.IndexManifest(
                        "other-config",
                        DocumentParserRegistry.PARSER_VERSION,
                        DocumentChunker.STRATEGY,
                        200,
                        40,
                        "text-embedding-3-small",
                        1536,
                        "document_chunks_v1"))
                .block();
        repository.insertVersion(new VersionRecord(
                        "newer-version",
                        documentId,
                        contentHash,
                        DocumentService.READY,
                        1,
                        null,
                        null,
                        "other-config",
                        Instant.parse("2026-12-27T00:00:00Z"),
                        Instant.parse("2026-12-27T00:00:00Z")),
                "guide.md").block();
        repository.activateVersion(documentId, "newer-version", contentHash, Instant.now()).block();

        ingestionService.ingest(original.response().versionId()).block();

        DocumentRecord document = repository.findById(documentId).block();
        assertThat(document).isNotNull();
        assertThat(document.activeVersionId()).isEqualTo("newer-version");
    }

    @Test
    void failsWhenVersionUsesDifferentEmbeddingModel() {
        byte[] content = "# Guide\nContent.".getBytes(StandardCharsets.UTF_8);
        RegistrationResult registration = documentService.register(
                        "guide.md", "text/markdown", content, "test://guide")
                .block();
        String contentHash = Hashing.sha256(content);

        repository.insertManifest(new DocumentModels.IndexManifest(
                        "other-config",
                        DocumentParserRegistry.PARSER_VERSION,
                        DocumentChunker.STRATEGY,
                        400,
                        60,
                        "other-model",
                        1536,
                        "document_chunks_v1"))
                .block();
        repository.insertVersion(new VersionRecord(
                        "other-version",
                        registration.response().documentId(),
                        contentHash,
                        DocumentService.INDEXING,
                        null,
                        null,
                        null,
                        "other-config",
                        Instant.parse("2026-12-27T00:00:00Z"),
                        null),
                "guide.md").block();

        ingestionService.ingest("other-version").block();

        VersionRecord version = repository.findVersion("other-version").block();
        assertThat(version).isNotNull();
        assertThat(version.status()).isEqualTo(DocumentService.FAILED);
        assertThat(version.errorMessage()).contains("Unsupported embedding model");
    }

    @Test
    void ingestsAsynchronously() {
        RegistrationResult registration = register("# Guide\nAsync ingestion.");
        String versionId = registration.response().versionId();

        ingestionService.ingestAsync(versionId);

        Mono<VersionRecord> ready = Mono.defer(() -> repository.findVersion(versionId))
                .filter(version -> DocumentService.READY.equals(version.status()))
                .repeatWhenEmpty(repeat -> repeat.delayElements(Duration.ofMillis(50)))
                .timeout(Duration.ofSeconds(10));
        StepVerifier.create(ready).expectNextCount(1).verifyComplete();
    }

    @Test
    void rejectsUnknownVersion() {
        StepVerifier.create(ingestionService.ingest("missing"))
                .expectError(IllegalStateException.class)
                .verify();
    }

    private RegistrationResult register(String content) {
        return documentService.register(
                        "guide.md",
                        "text/markdown",
                        content.getBytes(StandardCharsets.UTF_8),
                        "test://guide")
                .block();
    }

    private Mono<Void> execute(String sql) {
        return databaseClient.sql(sql).fetch().rowsUpdated().then();
    }
}