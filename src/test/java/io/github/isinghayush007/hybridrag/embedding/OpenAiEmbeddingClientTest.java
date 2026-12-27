package io.github.isinghayush007.hybridrag.embedding;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class OpenAiEmbeddingClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

    private HttpServer server;
    private volatile int responseStatus = 200;
    private volatile String responseBody;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/embeddings", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void batchesInputsAndPreservesOrder() {
        OpenAiEmbeddingClient client = client("");
        List<String> texts = IntStream.range(0, 250).mapToObj(index -> "text-" + index).toList();

        StepVerifier.create(client.embed(texts))
                .assertNext(embeddings -> {
                    assertThat(embeddings).hasSize(250);
                    IntStream.range(0, embeddings.size()).forEach(index -> {
                        assertThat(embeddings.get(index)[0]).isEqualTo((float) index);
                        assertThat(embeddings.get(index)[1]).isEqualTo(1.0f);
                    });
                })
                .verifyComplete();

        assertThat(requests).hasSize(3);
        assertThat(requests).allSatisfy(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.path()).isEqualTo("/v1/embeddings");
            assertThat(json(request.body()).get("model").asText())
                    .isEqualTo("text-embedding-3-small");
        });
        assertThat(requests).extracting(request -> json(request.body()).get("input").size())
                .containsExactly(100, 100, 50);
        assertThat(requests).extracting(request -> json(request.body()).get("input").get(0).asText())
                .containsExactly("text-0", "text-100", "text-200");
    }

    @Test
    void sendsBearerTokenWhenApiKeyConfigured() {
        OpenAiEmbeddingClient client = client("sk-test-secret");

        StepVerifier.create(client.embed(List.of("text-7")))
                .assertNext(embeddings -> assertThat(embeddings).hasSize(1))
                .verifyComplete();

        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().authorization()).isEqualTo("Bearer sk-test-secret");
    }

    @Test
    void omitsAuthorizationHeaderWhenApiKeyBlank() {
        OpenAiEmbeddingClient client = client("  ");

        StepVerifier.create(client.embed(List.of("text-7")))
                .assertNext(embeddings -> assertThat(embeddings).hasSize(1))
                .verifyComplete();

        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().authorization()).isNull();
    }

    @Test
    void httpErrorPropagatesWithoutLeakingBodyOrApiKey() {
        responseStatus = 500;
        OpenAiEmbeddingClient client = client("sk-test-secret");

        StepVerifier.create(client.embed(List.of("text-1")))
                .expectErrorSatisfies(error -> {
                    assertThat(error)
                            .isInstanceOf(OpenAiEmbeddingClient.OpenAiEmbeddingException.class);
                    assertThat(error.getMessage())
                            .contains("500")
                            .doesNotContain("upstream exploded")
                            .doesNotContain("sk-test-secret");
                })
                .verify();
    }

    @Test
    void missingDataFailsWithEmbeddingException() {
        responseBody = "{}";
        OpenAiEmbeddingClient client = client("");

        StepVerifier.create(client.embed(List.of("text-1")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(OpenAiEmbeddingClient.OpenAiEmbeddingException.class)
                        .hasMessageContaining("data"))
                .verify();
    }

    @Test
    void missingEmbeddingVectorFailsWithEmbeddingException() {
        responseBody = "{\"data\":[{}]}";
        OpenAiEmbeddingClient client = client("");

        StepVerifier.create(client.embed(List.of("text-1")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(OpenAiEmbeddingClient.OpenAiEmbeddingException.class)
                        .hasMessageContaining("vector"))
                .verify();
    }

    @Test
    void emptyInputReturnsEmptyListWithoutCallingApi() {
        OpenAiEmbeddingClient client = client("");

        StepVerifier.create(client.embed(List.of()))
                .assertNext(embeddings -> assertThat(embeddings).isEmpty())
                .verifyComplete();

        assertThat(requestCount.get()).isZero();
    }

    private OpenAiEmbeddingClient client(String apiKey) {
        return new OpenAiEmbeddingClient(
                WebClient.builder(),
                new RagProperties(
                        new RagProperties.Storage("./data/documents"),
                        new RagProperties.Chunking(400, 60),
                        new RagProperties.Embedding("text-embedding-3-small", 1536),
                        new RagProperties.Qdrant("http://localhost:6333", "document_chunks_v1"),
                        new RagProperties.Upload(26214400),
                        new RagProperties.Ingestion(4, 100)),
                new OpenAiProperties(apiKey, baseUrl() + "/v1"));
    }

    private String baseUrl() {
        InetSocketAddress address = server.getAddress();
        return "http://" + address.getAddress().getHostAddress() + ":" + address.getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new RecordedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION),
                requestBody));

        if (responseStatus != 200) {
            respond(exchange, responseStatus, "upstream exploded");
            return;
        }
        if (responseBody != null) {
            respond(exchange, 200, responseBody);
            return;
        }
        respond(exchange, 200, responseFor(requestBody));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private String responseFor(String requestBody) {
        JsonNode input = json(requestBody).get("input");
        StringBuilder data = new StringBuilder("{\"object\":\"list\",\"data\":[");
        IntStream.range(0, input.size()).forEach(index -> {
            if (index > 0) {
                data.append(',');
            }
            data.append("{\"object\":\"embedding\",\"index\":")
                    .append(index)
                    .append(",\"embedding\":[")
                    .append(input.get(index).asText().substring("text-".length()))
                    .append(".0,1.0]}");
        });
        return data.append("],\"model\":\"text-embedding-3-small\"," +
                        "\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}")
                .toString();
    }

    private static JsonNode json(String body) {
        try {
            return OBJECT_MAPPER.readTree(body);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record RecordedRequest(String method, String path, String authorization, String body) {
    }
}