package io.github.isinghayush007.hybridrag.index.qdrant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class QdrantChunkIndexTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String COLLECTION = "chunks_test";

    private final LinkedBlockingQueue<RecordedRequest> requests = new LinkedBlockingQueue<>();
    private HttpServer server;
    private QdrantChunkIndex index;
    private volatile int responseStatus = 200;
    private volatile String responseBody = "{}";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String url = "http://" + server.getAddress().getAddress().getHostAddress()
                + ":" + server.getAddress().getPort();
        index = new QdrantChunkIndex(WebClient.builder(), properties(url), OBJECT_MAPPER);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void checkReachableReadsCollections() {
        StepVerifier.create(index.checkReachable()).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.uri().getPath()).isEqualTo("/collections");
    }

    @Test
    void checkReachableFailsOnHttpError() {
        responseStatus = 503;
        responseBody = "unavailable";

        StepVerifier.create(index.checkReachable())
                .expectError(QdrantException.class)
                .verify();

        assertThat(takeRequest().method()).isEqualTo("GET");
    }

    @Test
    void ensureCollectionCreatesCollectionWithCosineVectors() throws Exception {
        StepVerifier.create(index.ensureCollection()).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("PUT");
        assertThat(request.uri().getPath()).isEqualTo("/collections/" + COLLECTION);
        JsonNode vectors = json(request).path("vectors");
        assertThat(vectors.path("size").asInt()).isEqualTo(3);
        assertThat(vectors.path("distance").asText()).isEqualTo("Cosine");
    }

    @Test
    void ensureCollectionTreatsAlreadyExistingCollectionAsSuccess() {
        responseStatus = 409;
        responseBody = "{\"status\":{\"error\":\"Collection already exists\"}}";

        StepVerifier.create(index.ensureCollection()).verifyComplete();

        assertThat(takeRequest().method()).isEqualTo("PUT");
    }

    @Test
    void upsertSendsPointsWithVectorsAndPayload() throws Exception {
        DocumentChunk chunk = chunk();
        float[] embedding = {0.25f, -0.5f, 0.75f};

        StepVerifier.create(index.upsert(List.of(chunk), List.of(embedding))).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("PUT");
        assertThat(request.uri().getPath()).isEqualTo("/collections/" + COLLECTION + "/points");
        assertThat(request.uri().getQuery()).isEqualTo("wait=true");
        JsonNode point = json(request).path("points").get(0);
        assertThat(point.path("id").asText()).isEqualTo(chunk.chunkId());
        assertThat(point.path("vector").size()).isEqualTo(3);
        assertThat(point.path("vector").get(0).floatValue()).isEqualTo(0.25f);
        assertThat(point.path("vector").get(1).floatValue()).isEqualTo(-0.5f);
        assertThat(point.path("vector").get(2).floatValue()).isEqualTo(0.75f);
        JsonNode payload = point.path("payload");
        assertThat(payload.path("chunk_id").asText()).isEqualTo(chunk.chunkId());
        assertThat(payload.path("document_id").asText()).isEqualTo("doc-1");
        assertThat(payload.path("version_id").asText()).isEqualTo("version-1");
        assertThat(payload.path("text").asText()).isEqualTo("Install the service.");
        assertThat(payload.path("heading_path").size()).isEqualTo(2);
        assertThat(payload.path("heading_path").get(0).asText()).isEqualTo("Guide");
        assertThat(payload.path("heading_path").get(1).asText()).isEqualTo("Install");
        assertThat(payload.path("source_uri").asText()).isEqualTo("upload://guide.md");
        assertThat(payload.path("page_number").asInt()).isEqualTo(3);
        assertThat(payload.path("token_count").asInt()).isEqualTo(7);
        assertThat(payload.path("content_sha256").asText()).isEqualTo("a".repeat(64));
        assertThat(payload.path("index_config_hash").asText()).isEqualTo("config-hash");
    }

    @Test
    void upsertRejectsMismatchedEmbeddingCount() {
        StepVerifier.create(index.upsert(List.of(chunk()), List.of()))
                .expectError(IllegalArgumentException.class)
                .verify();

        assertThat(requests).isEmpty();
    }

    @Test
    void searchParsesHits() throws Exception {
        responseBody = """
                {"result":[{"id":"11111111-1111-1111-1111-111111111111","score":0.91,
                "payload":{"chunk_id":"11111111-1111-1111-1111-111111111111",
                "document_id":"doc-1","version_id":"version-1","text":"Install the service.",
                "source_uri":"upload://guide.md","heading_path":["Guide","Install"],"page_number":3}}]}
                """;

        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5))
                .assertNext(hits -> {
                    assertThat(hits).hasSize(1);
                    assertThat(hits.getFirst()).isEqualTo(new ChunkHit(
                            "11111111-1111-1111-1111-111111111111",
                            "doc-1",
                            "version-1",
                            "Install the service.",
                            0.91f,
                            "upload://guide.md",
                            List.of("Guide", "Install"),
                            3));
                })
                .verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath())
                .isEqualTo("/collections/" + COLLECTION + "/points/search");
        JsonNode body = json(request);
        assertThat(body.path("vector").size()).isEqualTo(3);
        assertThat(body.path("limit").asInt()).isEqualTo(5);
        assertThat(body.path("with_payload").asBoolean()).isTrue();
    }

    @Test
    void searchTreatsAbsentOptionalMetadataAsNullAndEmpty() {
        responseBody = """
                {"result":[{"id":"11111111-1111-1111-1111-111111111111","score":0.91,
                "payload":{"chunk_id":"11111111-1111-1111-1111-111111111111",
                "document_id":"doc-1","version_id":"version-1","text":"Install the service.",
                "source_uri":null,"heading_path":null,"page_number":null}}]}
                """;

        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5))
                .assertNext(hits -> {
                    ChunkHit hit = hits.getFirst();
                    assertThat(hit.sourceUri()).isNull();
                    assertThat(hit.headingPath()).isEmpty();
                    assertThat(hit.pageNumber()).isNull();
                    assertThatThrownBy(() -> hit.headingPath().add("Extra"))
                            .isInstanceOf(UnsupportedOperationException.class);
                })
                .verifyComplete();
    }

    @Test
    void searchTreatsMissingOptionalMetadataAsNullAndEmpty() {
        responseBody = """
                {"result":[{"id":"11111111-1111-1111-1111-111111111111","score":0.91,
                "payload":{"chunk_id":"11111111-1111-1111-1111-111111111111",
                "document_id":"doc-1","version_id":"version-1","text":"Install the service."}}]}
                """;

        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5))
                .assertNext(hits -> {
                    ChunkHit hit = hits.getFirst();
                    assertThat(hit.sourceUri()).isNull();
                    assertThat(hit.headingPath()).isEmpty();
                    assertThat(hit.pageNumber()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void searchWithVersionFilterSendsVersionMatchAny() throws Exception {
        StepVerifier.create(index.search(
                        new float[] {0.1f, 0.2f, 0.3f}, 5, List.of("version-1", "version-2")))
                .assertNext(hits -> assertThat(hits).isEmpty())
                .verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath())
                .isEqualTo("/collections/" + COLLECTION + "/points/search");
        JsonNode body = json(request);
        assertThat(body.path("vector").size()).isEqualTo(3);
        assertThat(body.path("limit").asInt()).isEqualTo(5);
        assertThat(body.path("with_payload").asBoolean()).isTrue();
        JsonNode condition = body.path("filter").path("must").get(0);
        assertThat(condition.path("key").asText()).isEqualTo("version_id");
        assertThat(condition.path("match").path("any").get(0).asText()).isEqualTo("version-1");
        assertThat(condition.path("match").path("any").get(1).asText()).isEqualTo("version-2");
    }

    @Test
    void searchWithEmptyVersionIdsMakesNoHttpRequest() {
        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5, List.of()))
                .assertNext(hits -> assertThat(hits).isEmpty())
                .verifyComplete();
        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5, null))
                .assertNext(hits -> assertThat(hits).isEmpty())
                .verifyComplete();

        assertThat(requests).isEmpty();
    }

    @Test
    void deleteByDocumentSendsDocumentFilter() throws Exception {
        StepVerifier.create(index.deleteByDocument("doc-1")).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath())
                .isEqualTo("/collections/" + COLLECTION + "/points/delete");
        assertThat(request.uri().getQuery()).isEqualTo("wait=true");
        JsonNode condition = json(request).path("filter").path("must").get(0);
        assertThat(condition.path("key").asText()).isEqualTo("document_id");
        assertThat(condition.path("match").path("value").asText()).isEqualTo("doc-1");
    }

    @Test
    void deleteByVersionSendsVersionFilter() throws Exception {
        StepVerifier.create(index.deleteByVersion("version-1")).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("POST");
        JsonNode condition = json(request).path("filter").path("must").get(0);
        assertThat(condition.path("key").asText()).isEqualTo("version_id");
        assertThat(condition.path("match").path("value").asText()).isEqualTo("version-1");
    }

    @Test
    void httpErrorsExposeStatusWithoutResponseBody() {
        responseStatus = 500;
        responseBody = "sensitive-detail";

        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 1))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(QdrantException.class);
                    QdrantException qdrantError = (QdrantException) error;
                    assertThat(qdrantError.statusCode().value()).isEqualTo(500);
                    assertThat(qdrantError.getMessage()).doesNotContain("sensitive-detail");
                })
                .verify();

        assertThat(takeRequest().method()).isEqualTo("POST");
    }

    @Test
    void exactSearchSendsParamsExactTrue() throws Exception {
        responseBody = "{\"result\":[]}";

        StepVerifier.create(index.searchExact(
                        new float[] {0.1f, 0.2f, 0.3f}, 5, List.of("version-1")))
                .assertNext(hits -> assertThat(hits).isEmpty())
                .verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri().getPath())
                .isEqualTo("/collections/" + COLLECTION + "/points/search");
        JsonNode body = json(request);
        assertThat(body.path("params").path("exact").asBoolean()).isTrue();
        assertThat(body.path("filter").path("must").get(0).path("key").asText())
                .isEqualTo("version_id");
    }

    @Test
    void normalSearchOmitsExactParams() throws Exception {
        StepVerifier.create(index.search(new float[] {0.1f, 0.2f, 0.3f}, 5))
                .assertNext(hits -> assertThat(hits).isEmpty())
                .verifyComplete();

        assertThat(json(takeRequest()).has("params")).isFalse();
    }

    @Test
    void collectionStatusReadsHnswReadiness() throws Exception {
        responseBody = """
                {"result":{"status":"green","points_count":12,"indexed_vectors_count":12,
                "vectors_count":12,"config":{"hnsw_config":{"m":16,"ef_construct":100}}}}
                """;

        StepVerifier.create(index.collectionStatus())
                .assertNext(status -> {
                    assertThat(status.status()).isEqualTo("green");
                    assertThat(status.pointsCount()).isEqualTo(12);
                    assertThat(status.indexedVectorsCount()).isEqualTo(12);
                    assertThat(status.hnswM()).isEqualTo(16);
                    assertThat(status.hnswEfConstruct()).isEqualTo(100);
                    assertThat(status.isGreen()).isTrue();
                    assertThat(status.hasIndexedVectors()).isTrue();
                    assertThat(status.isReady()).isTrue();
                    assertThat(status.hnswReady()).isTrue();
                    assertThat(status.isFullyIndexed()).isTrue();
                })
                .verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.uri().getPath()).isEqualTo("/collections/" + COLLECTION);
    }

    @Test
    void collectionIsNotReadyBeforeVectorsAreIndexed() {
        responseBody = """
                {"result":{"status":"green","points_count":12,"indexed_vectors_count":0,
                "vectors_count":12,"config":{"hnsw_config":{"m":16,"ef_construct":100}}}}
                """;

        StepVerifier.create(index.isReady())
                .assertNext(ready -> assertThat(ready).isFalse())
                .verifyComplete();
    }

    @Test
    void deleteCollectionUsesDeleteAndAcceptsMissingCollection() {
        responseStatus = 404;
        responseBody = "{\"status\":{\"error\":\"not found\"}}";

        StepVerifier.create(index.deleteCollection()).verifyComplete();

        RecordedRequest request = takeRequest();
        assertThat(request.method()).isEqualTo("DELETE");
        assertThat(request.uri().getPath()).isEqualTo("/collections/" + COLLECTION);
    }

    private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new RecordedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI(),
                    exchange.getRequestBody().readAllBytes()));
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static RagProperties properties(String url) {
        return new RagProperties(
                new RagProperties.Storage("./data/documents"),
                new RagProperties.Chunking(400, 60),
                new RagProperties.Embedding("text-embedding-3-small", 3),
                new RagProperties.Qdrant(url, COLLECTION),
                new RagProperties.Upload(1024),
                new RagProperties.Ingestion(4, 100));
    }

    private static DocumentChunk chunk() {
        return new DocumentChunk(
                "11111111-1111-1111-1111-111111111111",
                "doc-1",
                "version-1",
                0,
                "upload://guide.md",
                List.of("Guide", "Install"),
                3,
                "Install the service.",
                7,
                "a".repeat(64),
                "config-hash",
                "v1",
                "heading",
                Instant.parse("2026-12-26T00:00:00Z"));
    }

    private RecordedRequest takeRequest() {
        try {
            RecordedRequest request = requests.poll(5, TimeUnit.SECONDS);
            assertThat(request).isNotNull();
            return request;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static JsonNode json(RecordedRequest request) throws IOException {
        return OBJECT_MAPPER.readTree(request.body());
    }

    private record RecordedRequest(String method, URI uri, byte[] body) {
    }
}