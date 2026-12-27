package io.github.isinghayush007.hybridrag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthControllerTest extends PostgresIntegrationTestBase {

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private DatabaseClient databaseClient;

    @Autowired
    private DocumentRepository repository;

    @Autowired
    private IndexConfig indexConfig;

    @MockitoBean
    private QdrantChunkIndex qdrantIndex;

    @BeforeEach
    void prepare() {
        when(qdrantIndex.checkReachable()).thenReturn(Mono.empty());
        databaseClient.sql("UPDATE documents SET active_version_id = NULL").fetch().rowsUpdated()
                .then(databaseClient.sql("DELETE FROM ingestion_runs").fetch().rowsUpdated())
                .then(databaseClient.sql("DELETE FROM document_versions").fetch().rowsUpdated())
                .then(databaseClient.sql("DELETE FROM documents").fetch().rowsUpdated())
                .then(databaseClient.sql("DELETE FROM index_manifests").fetch().rowsUpdated())
                .block();
    }

    @Test
    void livenessStaysUpIndependentlyOfDependencies() {
        when(qdrantIndex.checkReachable())
                .thenReturn(Mono.error(new IllegalStateException("qdrant is down")));

        webTestClient.get().uri("/health/live").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void readinessIsUpAndCreatesTheCurrentManifestOnAnEmptyRegistry() {
        webTestClient.get().uri("/health/ready").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.up").doesNotExist()
                .jsonPath("$.components.postgres.status").isEqualTo("UP")
                .jsonPath("$.components.qdrant.status").isEqualTo("UP")
                .jsonPath("$.components.lucene.status").isEqualTo("UP")
                .jsonPath("$.components.indexManifest.status").isEqualTo("UP");

        assertThat(repository.findIndexManifest(indexConfig.hash()).block()).isNotNull();
    }

    @Test
    void readinessIsDownWithComponentDetailsWhenADependencyFails() {
        when(qdrantIndex.checkReachable())
                .thenReturn(Mono.error(new IllegalStateException("connection refused")));

        webTestClient.get().uri("/health/ready").exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody()
                .jsonPath("$.status").isEqualTo("DOWN")
                .jsonPath("$.up").doesNotExist()
                .jsonPath("$.components.qdrant.status").isEqualTo("DOWN")
                .jsonPath("$.components.qdrant.detail").isNotEmpty()
                .jsonPath("$.components.postgres.status").isEqualTo("UP")
                .jsonPath("$.components.lucene.status").isEqualTo("UP")
                .jsonPath("$.components.indexManifest.status").isEqualTo("UP");
    }
}