package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.publisher.Mono;

@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DocumentControllerIntegrationTest extends PostgresIntegrationTestBase {

    @TempDir
    static Path storage;

    @MockitoBean
    private LuceneChunkIndex luceneIndex;

    @MockitoBean
    private QdrantChunkIndex qdrantIndex;

    @MockitoBean
    private DocumentIngestionService ingestionService;

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rag.storage.path", () -> storage.toString());
        registry.add("rag.upload.max-bytes", () -> "64");
    }

    @BeforeEach
    void prepare() {
        when(luceneIndex.deleteByDocument(anyString())).thenReturn(Mono.empty());
        when(qdrantIndex.deleteByDocument(anyString())).thenReturn(Mono.empty());
        when(ingestionService.ingestAsync(anyString())).thenReturn(true);
        execute("UPDATE documents SET active_version_id = NULL")
                .then(execute("DELETE FROM ingestion_runs"))
                .then(execute("DELETE FROM document_versions"))
                .then(execute("DELETE FROM documents"))
                .then(execute("DELETE FROM index_manifests"))
                .block();
    }

    @Test
    void uploadsListsAndGetsDocuments() {
        byte[] content = "# Guide\nUse virtual threads.".getBytes(StandardCharsets.UTF_8);

        IngestionResponse created = upload(content, "guide.md", "test://guide")
                .expectStatus().isAccepted()
                .expectBody(IngestionResponse.class)
                .returnResult().getResponseBody();

        assertThat(created).isNotNull();
        assertThat(created.status()).isEqualTo(DocumentService.INDEXING);
        verify(ingestionService).ingestAsync(created.versionId());

        webTestClient.get().uri("/v1/documents").exchange()
                .expectStatus().isOk()
                .expectBodyList(DocumentView.class)
                .hasSize(1);

        webTestClient.get().uri("/v1/documents/{id}", created.documentId()).exchange()
                .expectStatus().isOk()
                .expectBody(DocumentView.class)
                .value(view -> {
                    assertThat(view.sourceUri()).isEqualTo("test://guide");
                    assertThat(view.versions()).singleElement().satisfies(version ->
                            assertThat(version.versionId()).isEqualTo(created.versionId()));
                });

        IngestionResponse duplicate = upload(content, "guide.md", "test://guide")
                .expectStatus().isOk()
                .expectBody(IngestionResponse.class)
                .returnResult().getResponseBody();

        assertThat(duplicate).isEqualTo(created);
    }

    @Test
    void deletesDocumentsAndUnreferencedRawFiles() {
        byte[] content = "# Guide\nShared.".getBytes(StandardCharsets.UTF_8);

        IngestionResponse first = upload(content, "first.md", "test://first")
                .expectStatus().isAccepted()
                .expectBody(IngestionResponse.class)
                .returnResult().getResponseBody();
        IngestionResponse second = upload(content, "second.md", "test://second")
                .expectStatus().isAccepted()
                .expectBody(IngestionResponse.class)
                .returnResult().getResponseBody();

        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        Path rawFile = storage.resolve(Hashing.sha256(content) + ".bin");
        assertThat(Files.exists(rawFile)).isTrue();

        webTestClient.delete().uri("/v1/documents/{id}", first.documentId()).exchange()
                .expectStatus().isNoContent();
        assertThat(Files.exists(rawFile)).isTrue();

        webTestClient.delete().uri("/v1/documents/{id}", second.documentId()).exchange()
                .expectStatus().isNoContent();
        assertThat(Files.exists(rawFile)).isFalse();

        webTestClient.get().uri("/v1/documents/{id}", first.documentId()).exchange()
                .expectStatus().isNotFound();
        webTestClient.delete().uri("/v1/documents/{id}", first.documentId()).exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void returnsServiceUnavailableWhenIngestionIsSaturated() {
        when(ingestionService.ingestAsync(anyString())).thenReturn(false);
        byte[] content = "# Guide\nCapacity.".getBytes(StandardCharsets.UTF_8);

        upload(content, "guide.md", "test://capacity")
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle())
                        .isEqualTo("INGESTION_CAPACITY_EXCEEDED"));
    }

    @Test
    void rejectsUnsupportedDocuments() {
        upload("a,b".getBytes(StandardCharsets.UTF_8), "data.csv", "test://data")
                .expectStatus().isBadRequest()
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle())
                        .isEqualTo("UNSUPPORTED_DOCUMENT_TYPE"));
    }

    @Test
    void rejectsDocumentsOverTheConfiguredLimit() {
        byte[] content = "x".repeat(65).getBytes(StandardCharsets.UTF_8);

        upload(content, "guide.md", "test://large")
                .expectStatus().isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE)
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle()).isEqualTo("DOCUMENT_TOO_LARGE"));
    }

    @Test
    void rejectsMultipartRequestWithoutFilePart() {
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("sourceUri", "test://missing");

        webTestClient.post().uri("/v1/documents")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(builder.build()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void rejectsMultipartRequestWithoutBoundary() {
        webTestClient.post().uri("/v1/documents")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .bodyValue("not a multipart body")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void returnsNotFoundForUnknownDocument() {
        webTestClient.get().uri("/v1/documents/missing").exchange()
                .expectStatus().isNotFound()
                .expectBody(ProblemDetail.class)
                .value(problem -> assertThat(problem.getTitle()).isEqualTo("DOCUMENT_NOT_FOUND"));
    }

    private WebTestClient.ResponseSpec upload(byte[] content, String fileName, String sourceUri) {
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("file", new ByteArrayResource(content) {
            @Override
            public String getFilename() {
                return fileName;
            }
        });
        builder.part("sourceUri", sourceUri);
        return webTestClient.post()
                .uri("/v1/documents")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(builder.build()))
                .exchange();
    }

    private Mono<Void> execute(String sql) {
        return databaseClient.sql(sql).fetch().rowsUpdated().then();
    }
}