package io.github.isinghayush007.hybridrag.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.document.DocumentModels.IndexManifest;
import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class DependencyReadinessTest {

    private static final String CONFIG_HASH = "config-hash";

    @Mock
    private DocumentRepository repository;

    @Mock
    private QdrantChunkIndex qdrantIndex;

    @Mock
    private LuceneChunkIndex luceneIndex;

    @Mock
    private IndexConfig indexConfig;

    private DependencyReadiness readiness;

    @BeforeEach
    void setUp() {
        readiness = new DependencyReadiness(repository, qdrantIndex, luceneIndex, indexConfig);
        when(indexConfig.hash()).thenReturn(CONFIG_HASH);
        when(repository.isReachable()).thenReturn(Mono.just(true));
        when(qdrantIndex.checkReachable()).thenReturn(Mono.empty());
        when(luceneIndex.checkReadable()).thenReturn(Mono.empty());
        when(repository.findIndexManifest(CONFIG_HASH)).thenReturn(Mono.just(manifest()));
    }

    @Test
    void allDependenciesUp() {
        StepVerifier.create(readiness.check())
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("UP");
                    assertThat(result.isUp()).isTrue();
                    assertThat(result.components()).containsOnlyKeys(
                            "postgres", "qdrant", "lucene", "indexManifest");
                    assertThat(result.components().values())
                            .allMatch(component -> "UP".equals(component.status()));
                })
                .verifyComplete();
    }

    @Test
    void postgresDown() {
        when(repository.isReachable())
                .thenReturn(Mono.error(new IllegalStateException("connection refused")));

        assertOnlyComponentDown("postgres");
    }

    @Test
    void qdrantDown() {
        when(qdrantIndex.checkReachable())
                .thenReturn(Mono.error(new IllegalStateException("connection refused")));

        assertOnlyComponentDown("qdrant");
    }

    @Test
    void luceneDown() {
        when(luceneIndex.checkReadable())
                .thenReturn(Mono.error(new IllegalStateException("index is closed")));

        assertOnlyComponentDown("lucene");
    }

    @Test
    void indexManifestDown() {
        when(indexConfig.manifest()).thenReturn(manifest());
        when(repository.findIndexManifest(CONFIG_HASH)).thenReturn(Mono.empty());
        when(repository.insertManifest(any())).thenReturn(Mono.empty());

        assertOnlyComponentDown("indexManifest");
    }

    @Test
    void missingCurrentManifestIsCreatedFromIndexConfig() {
        when(indexConfig.manifest()).thenReturn(manifest());
        when(repository.findIndexManifest(CONFIG_HASH))
                .thenReturn(Mono.empty())
                .thenReturn(Mono.just(manifest()));
        when(repository.insertManifest(manifest())).thenReturn(Mono.empty());

        StepVerifier.create(readiness.check())
                .assertNext(result -> assertThat(result.status()).isEqualTo("UP"))
                .verifyComplete();

        verify(repository).insertManifest(manifest());
    }

    @Test
    void hungDependencyTimesOut() {
        when(qdrantIndex.checkReachable()).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> readiness.check())
                .thenAwait(DependencyReadiness.PROBE_TIMEOUT.plusSeconds(1))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("DOWN");
                    assertThat(result.components().get("qdrant").status()).isEqualTo("DOWN");
                    assertThat(result.components().get("qdrant").detail())
                            .isEqualTo("timed out after 2000ms");
                    assertThat(result.components().get("postgres").status()).isEqualTo("UP");
                })
                .verifyComplete();
    }

    private void assertOnlyComponentDown(String expectedDown) {
        StepVerifier.create(readiness.check())
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("DOWN");
                    assertThat(result.isUp()).isFalse();
                    assertThat(result.components()).hasSize(4);
                    result.components().forEach((name, component) ->
                            assertThat(component.status())
                                    .as(name)
                                    .isEqualTo(name.equals(expectedDown) ? "DOWN" : "UP"));
                    assertThat(result.components().get(expectedDown).detail()).isNotBlank();
                })
                .verifyComplete();
    }

    private static IndexManifest manifest() {
        return new IndexManifest(
                CONFIG_HASH, "parser-v1", "test-strategy", 400, 60,
                "text-embedding-3-small", 1536, "document_chunks_v1");
    }
}