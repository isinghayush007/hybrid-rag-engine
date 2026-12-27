package io.github.isinghayush007.hybridrag.index.qdrant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Dense vector index backed by a single Qdrant collection. */
@Component
public class QdrantChunkIndex {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final String collection;
    private final int dimensions;

    public QdrantChunkIndex(
            WebClient.Builder webClientBuilder, RagProperties properties, ObjectMapper objectMapper) {
        this.webClient = webClientBuilder.baseUrl(properties.qdrant().url()).build();
        this.objectMapper = objectMapper;
        this.collection = properties.qdrant().collection();
        this.dimensions = properties.embedding().dimensions();
    }

    public Mono<Void> checkReachable() {
        return webClient.get()
                .uri("/collections")
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.releaseBody();
                    }
                    return statusError(response);
                });
    }

    public Mono<Void> ensureCollection() {
        ObjectNode vectors = objectMapper.createObjectNode()
                .put("size", dimensions)
                .put("distance", "Cosine");
        ObjectNode body = objectMapper.createObjectNode();
        body.set("vectors", vectors);
        return webClient.put()
                .uri("/collections/{collection}", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()
                            || response.statusCode().value() == HttpStatus.CONFLICT.value()) {
                        // Qdrant answers 409 when the collection already exists.
                        return response.releaseBody();
                    }
                    return statusError(response);
                });
    }

    public Mono<Void> upsert(List<DocumentChunk> chunks, List<float[]> embeddings) {
        return Mono.defer(() -> {
            if (chunks.size() != embeddings.size()) {
                return Mono.error(new IllegalArgumentException(
                        "chunks and embeddings must have equal sizes"));
            }
            if (chunks.isEmpty()) {
                return Mono.empty();
            }
            ArrayNode points = objectMapper.createArrayNode();
            IntStream.range(0, chunks.size())
                    .forEach(index -> points.add(point(chunks.get(index), embeddings.get(index))));
            ObjectNode body = objectMapper.createObjectNode();
            body.set("points", points);
            return webClient.put()
                    .uri(builder -> builder.path("/collections/{collection}/points")
                            .queryParam("wait", "true")
                            .build(collection))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .exchangeToMono(response -> response.statusCode().is2xxSuccessful()
                            ? response.releaseBody()
                            : statusError(response));
        });
    }

    public Mono<Void> deleteByDocument(String documentId) {
        return deleteByField("document_id", documentId);
    }

    public Mono<Void> deleteByVersion(String versionId) {
        return deleteByField("version_id", versionId);
    }

    private Mono<Void> deleteByField(String field, String value) {
        ObjectNode match = objectMapper.createObjectNode().put("value", value);
        ObjectNode condition = objectMapper.createObjectNode().put("key", field);
        condition.set("match", match);
        ObjectNode filter = objectMapper.createObjectNode();
        filter.set("must", objectMapper.createArrayNode().add(condition));
        ObjectNode body = objectMapper.createObjectNode();
        body.set("filter", filter);
        return webClient.post()
                .uri(builder -> builder.path("/collections/{collection}/points/delete")
                        .queryParam("wait", "true")
                        .build(collection))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchangeToMono(response -> response.statusCode().is2xxSuccessful()
                        ? response.releaseBody()
                        : statusError(response));
    }

    public Mono<List<ChunkHit>> search(float[] vector, int limit) {
        return searchInternal(vector, limit, null);
    }

    public Mono<List<ChunkHit>> search(float[] vector, int limit, List<String> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return Mono.just(List.of());
        }
        return searchInternal(vector, limit, versionIds);
    }

    private Mono<List<ChunkHit>> searchInternal(float[] vector, int limit, List<String> versionIds) {
        ObjectNode body = objectMapper.createObjectNode();
        body.set("vector", objectMapper.valueToTree(vector));
        body.put("limit", limit).put("with_payload", true);
        if (versionIds != null && !versionIds.isEmpty()) {
            ObjectNode match = objectMapper.createObjectNode();
            match.set("any", objectMapper.valueToTree(versionIds));
            ObjectNode condition = objectMapper.createObjectNode().put("key", "version_id");
            condition.set("match", match);
            ObjectNode filter = objectMapper.createObjectNode();
            filter.set("must", objectMapper.createArrayNode().add(condition));
            body.set("filter", filter);
        }
        return webClient.post()
                .uri("/collections/{collection}/points/search", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchangeToMono(response -> {
                    if (!response.statusCode().is2xxSuccessful()) {
                        return statusError(response);
                    }
                    return response.bodyToMono(JsonNode.class).map(this::toHits);
                });
    }

    private ObjectNode point(DocumentChunk chunk, float[] embedding) {
        ObjectNode payload = objectMapper.createObjectNode()
                .put("chunk_id", chunk.chunkId())
                .put("document_id", chunk.documentId())
                .put("version_id", chunk.versionId())
                .put("text", chunk.text())
                .put("source_uri", chunk.sourceUri())
                .put("page_number", chunk.pageNumber())
                .put("token_count", chunk.tokenCount())
                .put("content_sha256", chunk.contentSha256())
                .put("index_config_hash", chunk.indexConfigHash());
        payload.set("heading_path", objectMapper.valueToTree(chunk.headingPath()));
        ObjectNode point = objectMapper.createObjectNode().put("id", chunk.chunkId());
        point.set("vector", objectMapper.valueToTree(embedding));
        point.set("payload", payload);
        return point;
    }

    private List<ChunkHit> toHits(JsonNode response) {
        return StreamSupport.stream(response.path("result").spliterator(), false)
                .map(this::toHit)
                .toList();
    }

    private ChunkHit toHit(JsonNode point) {
        JsonNode payload = point.path("payload");
        return new ChunkHit(
                payload.path("chunk_id").asText(),
                payload.path("document_id").asText(),
                payload.path("version_id").asText(),
                payload.path("text").asText(),
                (float) point.path("score").asDouble(),
                sourceUri(payload.path("source_uri")),
                headingPath(payload.path("heading_path")),
                pageNumber(payload.path("page_number")));
    }

    private static String sourceUri(JsonNode sourceUri) {
        return sourceUri.isTextual() ? sourceUri.asText() : null;
    }

    private static List<String> headingPath(JsonNode headingPath) {
        if (!headingPath.isArray()) {
            return List.of();
        }
        return StreamSupport.stream(headingPath.spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }

    private static Integer pageNumber(JsonNode pageNumber) {
        return pageNumber.isNumber() ? pageNumber.asInt() : null;
    }

    private static <T> Mono<T> statusError(ClientResponse response) {
        HttpStatusCode status = response.statusCode();
        return response.releaseBody()
                .onErrorResume(ignored -> Mono.empty())
                .then(Mono.error(() -> new QdrantException(status)));
    }
}