package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DocumentServiceIntegrationTest extends PostgresIntegrationTestBase {

    @TempDir
    static Path storage;

    @Autowired
    private DocumentService service;

    @Autowired
    private DocumentRepository repository;

    @Autowired
    private RawDocumentStore rawDocumentStore;

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("rag.storage.path", () -> storage.toString());
    }

    @BeforeEach
    void cleanDatabase() {
        execute("UPDATE documents SET active_version_id = NULL")
                .then(execute("DELETE FROM ingestion_runs"))
                .then(execute("DELETE FROM document_versions"))
                .then(execute("DELETE FROM documents"))
                .then(execute("DELETE FROM index_manifests"))
                .block();
    }

    @Test
    void registersListsAndDeduplicatesDocuments() {
        byte[] content = "# Guide\nUse virtual threads.".getBytes(StandardCharsets.UTF_8);

        RegistrationResult first = service.register(
                "guide.md", "text/markdown", content, "test://guide").block();

        assertThat(first).isNotNull();
        assertThat(first.created()).isTrue();
        assertThat(first.response().status()).isEqualTo(DocumentService.INDEXING);

        RegistrationResult duplicate = service.register(
                "guide.md", "text/markdown", content, "test://guide").block();

        assertThat(duplicate).isNotNull();
        assertThat(duplicate.created()).isFalse();
        assertThat(duplicate.response()).isEqualTo(first.response());
        assertThat(repository.findVersions(first.response().documentId()).collectList().block())
                .hasSize(1);
        assertThat(rawDocumentStore.load(Hashing.sha256(content)).block()).isEqualTo(content);

        DocumentView view = service.get(first.response().documentId()).block();
        assertThat(view).isNotNull();
        assertThat(view.sourceUri()).isEqualTo("test://guide");
        assertThat(view.status()).isEqualTo(DocumentService.INDEXING);
        assertThat(view.versions()).singleElement().satisfies(version -> {
            assertThat(version.versionId()).isEqualTo(first.response().versionId());
            assertThat(version.status()).isEqualTo(DocumentService.INDEXING);
        });
        assertThat(service.list().collectList().block()).hasSize(1);
    }

    @Test
    void createsNewVersionWhenContentChanges() {
        byte[] first = "# Guide\nVersion one.".getBytes(StandardCharsets.UTF_8);
        byte[] second = "# Guide\nVersion two.".getBytes(StandardCharsets.UTF_8);

        RegistrationResult initial = service.register(
                "guide.md", "text/markdown", first, "test://guide").block();
        RegistrationResult updated = service.register(
                "guide.md", "text/markdown", second, "test://guide").block();

        assertThat(updated.response().documentId()).isEqualTo(initial.response().documentId());
        assertThat(updated.response().versionId()).isNotEqualTo(initial.response().versionId());
        assertThat(repository.findVersions(initial.response().documentId()).collectList().block())
                .hasSize(2);

        DocumentView view = service.get(initial.response().documentId()).block();
        assertThat(view.status()).isEqualTo(DocumentService.INDEXING);
        assertThat(view.versions()).hasSize(2);
    }

    @Test
    void rejectsUnsupportedDocuments() {
        StepVerifier.create(service.register(
                        "data.csv", "text/csv", "a,b".getBytes(StandardCharsets.UTF_8), "test://data"))
                .expectError(UnsupportedDocumentException.class)
                .verify();
    }

    @Test
    void rejectsEmptyDocuments() {
        StepVerifier.create(service.register(
                        "guide.md", "text/markdown", new byte[0], "test://guide"))
                .expectError(InvalidDocumentException.class)
                .verify();
    }

    @Test
    void returnsNotFoundForUnknownDocument() {
        StepVerifier.create(service.get("missing"))
                .expectError(DocumentNotFoundException.class)
                .verify();
    }

    private Mono<Void> execute(String sql) {
        return databaseClient.sql(sql).fetch().rowsUpdated().then();
    }
}