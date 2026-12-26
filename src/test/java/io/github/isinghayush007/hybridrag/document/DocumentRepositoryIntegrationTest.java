package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DocumentRepositoryIntegrationTest extends PostgresIntegrationTestBase {

    private static final Instant CREATED_AT = Instant.parse("2026-12-26T10:00:00Z");
    private static final String CONTENT_SHA256 = "a".repeat(64);
    private static final String OTHER_CONTENT_SHA256 = "b".repeat(64);

    @Autowired
    private DocumentRepository repository;

    @Autowired
    private DatabaseClient databaseClient;

    @BeforeEach
    void cleanDatabase() {
        execute("UPDATE documents SET active_version_id = NULL")
                .then(execute("DELETE FROM ingestion_runs"))
                .then(execute("DELETE FROM document_versions"))
                .then(execute("DELETE FROM documents"))
                .block();
    }

    @Test
    void persistsAndReadsDocumentWithVersions() {
        DocumentRecord document = new DocumentRecord(
                "doc-1", "test://guide", "guide.md", CONTENT_SHA256,
                null, null, null, null, CREATED_AT, CREATED_AT);
        VersionRecord version = new VersionRecord(
                "ver-1", "doc-1", CONTENT_SHA256, "INDEXING", null, null, null,
                "config-hash", CREATED_AT, null);

        Mono<Void> setup = repository.insertDocument(document)
                .then(repository.insertVersion(version))
                .then(repository.insertIngestionRun("run-1", "ver-1", "QUEUED", CREATED_AT))
                .then(execute("UPDATE document_versions SET status = 'READY', chunk_count = 3 "
                        + "WHERE version_id = 'ver-1'"))
                .then(execute("UPDATE documents SET active_version_id = 'ver-1' "
                        + "WHERE document_id = 'doc-1'"));
        StepVerifier.create(setup).verifyComplete();

        StepVerifier.create(repository.findById("doc-1"))
                .assertNext(found -> {
                    assertThat(found.sourceUri()).isEqualTo("test://guide");
                    assertThat(found.activeVersionId()).isEqualTo("ver-1");
                    assertThat(found.status()).isEqualTo("READY");
                    assertThat(found.chunkCount()).isEqualTo(3);
                })
                .verifyComplete();
        StepVerifier.create(repository.findBySourceUri("test://guide"))
                .expectNextMatches(found -> found.documentId().equals("doc-1"))
                .verifyComplete();
        StepVerifier.create(repository.findVersion("ver-1"))
                .expectNextMatches(found -> found.status().equals("READY") && found.chunkCount().equals(3))
                .verifyComplete();
        StepVerifier.create(repository.findVersions("doc-1"))
                .expectNextMatches(found -> found.versionId().equals("ver-1"))
                .verifyComplete();
        StepVerifier.create(repository.findAll())
                .expectNextMatches(found -> found.documentId().equals("doc-1"))
                .verifyComplete();
        StepVerifier.create(databaseClient.sql(
                        "SELECT COUNT(*) AS count FROM ingestion_runs WHERE run_id = 'run-1'")
                        .map(row -> row.get("count", Long.class))
                        .one())
                .expectNext(1L)
                .verifyComplete();
    }

    @Test
    void updatesDocumentContent() {
        Instant updatedAt = CREATED_AT.plusSeconds(60);
        DocumentRecord document = new DocumentRecord(
                "doc-1", "test://guide", "guide.md", CONTENT_SHA256,
                null, null, null, null, CREATED_AT, CREATED_AT);

        Mono<DocumentRecord> updated = repository.insertDocument(document)
                .then(repository.updateDocumentContent("doc-1", "guide-v2.md", OTHER_CONTENT_SHA256, updatedAt))
                .then(repository.findById("doc-1"));

        StepVerifier.create(updated)
                .assertNext(found -> {
                    assertThat(found.sourceName()).isEqualTo("guide-v2.md");
                    assertThat(found.contentSha256()).isEqualTo(OTHER_CONTENT_SHA256);
                    assertThat(found.updatedAt()).isEqualTo(updatedAt);
                })
                .verifyComplete();
    }

    @Test
    void rejectsDuplicateVersionForSameContentAndConfig() {
        DocumentRecord document = new DocumentRecord(
                "doc-1", "test://guide", "guide.md", CONTENT_SHA256,
                null, null, null, null, CREATED_AT, CREATED_AT);
        VersionRecord first = new VersionRecord(
                "ver-1", "doc-1", CONTENT_SHA256, "INDEXING", null, null, null,
                "config-hash", CREATED_AT, null);
        VersionRecord duplicate = new VersionRecord(
                "ver-2", "doc-1", CONTENT_SHA256, "INDEXING", null, null, null,
                "config-hash", CREATED_AT, null);

        Mono<Void> insertion = repository.insertDocument(document)
                .then(repository.insertVersion(first))
                .then(repository.insertVersion(duplicate));

        StepVerifier.create(insertion)
                .expectError(DuplicateKeyException.class)
                .verify();
    }

    private Mono<Void> execute(String sql) {
        return databaseClient.sql(sql).fetch().rowsUpdated().then();
    }
}