package io.github.isinghayush007.hybridrag.health;

import io.github.isinghayush007.hybridrag.diagnostics.ErrorSanitizer;
import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.health.ReadinessResult.ComponentHealth;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Runs the dependency probes behind {@code /health/ready}. */
@Component
public class DependencyReadiness {

    static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final DocumentRepository repository;
    private final QdrantChunkIndex qdrantIndex;
    private final LuceneChunkIndex luceneIndex;
    private final IndexConfig indexConfig;

    public DependencyReadiness(
            DocumentRepository repository,
            QdrantChunkIndex qdrantIndex,
            LuceneChunkIndex luceneIndex,
            IndexConfig indexConfig) {
        this.repository = repository;
        this.qdrantIndex = qdrantIndex;
        this.luceneIndex = luceneIndex;
        this.indexConfig = indexConfig;
    }

    public Mono<ReadinessResult> check() {
        return Mono.zip(
                        guard(this::checkPostgres),
                        guard(this::checkQdrant),
                        guard(this::checkLucene),
                        guard(this::checkIndexManifest))
                .map(results -> result(
                        results.getT1(), results.getT2(), results.getT3(), results.getT4()));
    }

    private Mono<ComponentHealth> checkPostgres() {
        return repository.isReachable()
                .map(reachable -> reachable
                        ? ComponentHealth.up()
                        : ComponentHealth.down("SELECT 1 returned no row"))
                .defaultIfEmpty(ComponentHealth.down("PostgreSQL returned no result"));
    }

    private Mono<ComponentHealth> checkQdrant() {
        return qdrantIndex.checkReachable().then(Mono.just(ComponentHealth.up()));
    }

    private Mono<ComponentHealth> checkLucene() {
        return luceneIndex.checkReadable().then(Mono.just(ComponentHealth.up()));
    }

    private Mono<ComponentHealth> checkIndexManifest() {
        String hash = indexConfig.hash();
        return repository.findIndexManifest(hash)
                // A fresh registry has no manifest until the first upload. Seed the current
                // config's manifest on demand so an empty service can still become ready.
                .switchIfEmpty(Mono.defer(() -> repository.insertManifest(indexConfig.manifest())
                        .then(repository.findIndexManifest(hash))))
                .map(manifest -> ComponentHealth.up())
                .defaultIfEmpty(ComponentHealth.down("current index manifest is unavailable"));
    }

    private static Mono<ComponentHealth> guard(Supplier<Mono<ComponentHealth>> check) {
        return Mono.defer(check)
                .timeout(PROBE_TIMEOUT)
                .onErrorResume(error -> Mono.just(ComponentHealth.down(detail(error))));
    }

    private static String detail(Throwable error) {
        if (error instanceof TimeoutException) {
            return "timed out after " + PROBE_TIMEOUT.toMillis() + "ms";
        }
        return ErrorSanitizer.rootCauseMessage(error);
    }

    private static ReadinessResult result(
            ComponentHealth postgres,
            ComponentHealth qdrant,
            ComponentHealth lucene,
            ComponentHealth indexManifest) {
        Map<String, ComponentHealth> components = new LinkedHashMap<>();
        components.put("postgres", postgres);
        components.put("qdrant", qdrant);
        components.put("lucene", lucene);
        components.put("indexManifest", indexManifest);
        boolean up = components.values().stream()
                .allMatch(component -> "UP".equals(component.status()));
        return new ReadinessResult(up ? "UP" : "DOWN", components);
    }
}