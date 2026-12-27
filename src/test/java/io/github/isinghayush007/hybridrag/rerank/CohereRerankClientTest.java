package io.github.isinghayush007.hybridrag.rerank;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class CohereRerankClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String SUCCESS_BODY = """
            {"id":"rerank-1","results":[
              {"index":2,"relevance_score":0.25},
              {"index":0,"relevance_score":0.91},
              {"index":1,"relevance_score":0.91}
            ]}
            """.strip();

    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

    private HttpServer server;
    private ExecutorService executor;
    private volatile int responseStatus = 200;
    private volatile String responseBody;
    private volatile Integer firstResponseStatus;
    private volatile CountDownLatch firstRequestGate;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v2/rerank", this::handle);
        executor = Executors.newFixedThreadPool(4);
        server.setExecutor(executor);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void sendsRerankRequestAndMapsResultsInRelevanceOrder() {
        CohereRerankClient client = client("sk-test-secret");

        StepVerifier.create(client.rerank("capital of France", List.of("doc-0", "doc-1", "doc-2")))
                .assertNext(results -> {
                    assertThat(results).extracting(RerankResult::index).containsExactly(0, 1, 2);
                    assertThat(results).extracting(RerankResult::relevanceScore)
                            .containsExactly(0.91, 0.91, 0.25);
                })
                .verifyComplete();

        assertThat(requests).hasSize(1);
        RecordedRequest request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v2/rerank");
        assertThat(request.authorization()).isEqualTo("Bearer sk-test-secret");
        JsonNode body = json(request.body());
        assertThat(body.get("model").asText()).isEqualTo("rerank-v3.5");
        assertThat(body.get("query").asText()).isEqualTo("capital of France");
        assertThat(strings(body.get("documents"))).containsExactly("doc-0", "doc-1", "doc-2");
        assertThat(body.has("top_n")).isTrue();
        assertThat(body.has("topN")).isFalse();
        assertThat(body.get("top_n").asInt()).isEqualTo(3);
    }

    @Test
    void depthOverloadRequestsExplicitTopN() {
        CohereRerankClient client = client("sk-test-secret");

        StepVerifier.create(client.rerank(
                        "capital of France", List.of("doc-0", "doc-1", "doc-2"), 2))
                .assertNext(results -> assertThat(results).hasSize(3))
                .verifyComplete();

        assertThat(json(requests.getFirst().body()).get("top_n").asInt()).isEqualTo(2);
    }

    @Test
    void capsTopNAtDocumentCount() {
        CohereRerankClient client = client("", 2, 4000);

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                .assertNext(results -> assertThat(results).hasSize(3))
                .verifyComplete();

        assertThat(json(requests.getFirst().body()).get("top_n").asInt()).isEqualTo(2);
    }

    @Test
    void omitsAuthorizationHeaderWhenApiKeyBlank() {
        CohereRerankClient client = client("  ");

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                .assertNext(results -> assertThat(results).hasSize(3))
                .verifyComplete();

        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().authorization()).isNull();
    }

    @Test
    void emptyDocumentsReturnsEmptyListWithoutCallingApi() {
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of()))
                .assertNext(results -> assertThat(results).isEmpty())
                .verifyComplete();

        assertThat(requestCount.get()).isZero();
    }

    @Test
    void blankQueryIsRejectedWithoutCallingApi() {
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("  ", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(IllegalArgumentException.class);
                    assertThat(error.getMessage()).isEqualTo("Cohere rerank query must not be blank");
                })
                .verify();

        assertThat(requestCount.get()).isZero();
    }

    @Test
    void badRequestIsNotRetriedAndErrorIsSanitized() {
        responseStatus = 400;
        responseBody = "bad request: query capital of France document doc-secret key sk-test-secret";
        CohereRerankClient client = client("sk-test-secret");

        StepVerifier.create(client.rerank("capital of France", List.of("doc-secret")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage())
                            .contains("400")
                            .doesNotContain("bad request")
                            .doesNotContain("capital of France")
                            .doesNotContain("doc-secret")
                            .doesNotContain("sk-test-secret");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void serverErrorThenSuccessIsRetried() {
        firstResponseStatus = 500;
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                .assertNext(results -> {
                    assertThat(results).extracting(RerankResult::index).containsExactly(0, 1, 2);
                    assertThat(results).extracting(RerankResult::relevanceScore)
                            .containsExactly(0.91, 0.91, 0.25);
                })
                .verifyComplete();

        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void tooManyRequestsThenSuccessIsRetried() {
        firstResponseStatus = 429;
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                .assertNext(results -> assertThat(results).hasSize(3))
                .verifyComplete();

        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void serverErrorAfterRetryIsSanitized() {
        responseStatus = 500;
        responseBody = "upstream exploded: query=query document=doc-0 key=sk-test-secret";
        CohereRerankClient client = client("sk-test-secret");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage())
                            .contains("500")
                            .doesNotContain("upstream exploded")
                            .doesNotContain("query")
                            .doesNotContain("doc-0")
                            .doesNotContain("sk-test-secret");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void transportFailureIsSanitized() throws IOException {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            unusedPort = socket.getLocalPort();
        }
        CohereRerankClient client = new CohereRerankClient(
                WebClient.builder(),
                new CohereProperties(
                        "sk-test-secret",
                        "http://127.0.0.1:" + unusedPort,
                        "rerank-v3.5",
                        5,
                        1000));

        StepVerifier.create(client.rerank("secret query", List.of("secret document")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage())
                            .contains("transport failure")
                            .doesNotContain("secret query")
                            .doesNotContain("secret document")
                            .doesNotContain("sk-test-secret");
                })
                .verify();
    }

    @Test
    void timeoutIsRetriedOnce() {
        firstRequestGate = new CountDownLatch(1);
        CohereRerankClient client = client("", 5, 1000);

        try {
            StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                    .assertNext(results -> assertThat(results).hasSize(3))
                    .verifyComplete();

            assertThat(requestCount.get()).isEqualTo(2);
        } finally {
            firstRequestGate.countDown();
        }
    }

    @Test
    void invalidResponseIndexFailsWithoutRetrying() {
        responseBody = "{\"results\":[{\"index\":3,\"relevance_score\":0.5}]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("invalid document index");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void missingIndexFailsWithoutRetrying() {
        responseBody = "{\"results\":[{\"relevance_score\":0.5}]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("without an index");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void nullIndexFailsWithoutRetrying() {
        responseBody = "{\"results\":[{\"index\":null,\"relevance_score\":0.5}]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("without an index");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void missingRelevanceScoreFailsWithoutRetrying() {
        responseBody = "{\"results\":[{\"index\":0}]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("without a relevance score");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void nullRelevanceScoreFailsWithoutRetrying() {
        responseBody = "{\"results\":[{\"index\":0,\"relevance_score\":null}]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("without a relevance score");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void missingResultsFailsWithoutRetrying() {
        responseBody = "{\"id\":\"rerank-1\"}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("did not contain results");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void nullResultFailsWithoutRetrying() {
        responseBody = "{\"results\":[null]}";
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(CohereRerankClient.CohereRerankException.class);
                    assertThat(error.getMessage()).contains("null result");
                })
                .verify();

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void explicitTopNSendsRequestedDepth() {
        responseBody = """
                {"id":"rerank-1","results":[
                  {"index":1,"relevance_score":0.95},
                  {"index":0,"relevance_score":0.5}
                ]}
                """;
        CohereRerankClient client = client("", 5, 4000);

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1", "doc-2"), 2))
                .assertNext(results -> assertThat(results)
                        .extracting(RerankResult::index)
                        .containsExactly(1, 0))
                .verifyComplete();

        assertThat(json(requests.getFirst().body()).get("top_n").asInt()).isEqualTo(2);
    }

    @Test
    void explicitTopNIsCappedAtDocumentCount() {
        responseBody = """
                {"id":"rerank-1","results":[
                  {"index":1,"relevance_score":0.95},
                  {"index":0,"relevance_score":0.5}
                ]}
                """;
        CohereRerankClient client = client("", 5, 4000);

        StepVerifier.create(client.rerank("query", List.of("doc-0", "doc-1"), 10))
                .assertNext(results -> assertThat(results).hasSize(2))
                .verifyComplete();

        assertThat(json(requests.getFirst().body()).get("top_n").asInt()).isEqualTo(2);
    }

    @Test
    void nonPositiveTopNIsRejectedWithoutCallingApi() {
        CohereRerankClient client = client("");

        StepVerifier.create(client.rerank("query", List.of("doc-0"), 0))
                .expectError(IllegalArgumentException.class)
                .verify();

        assertThat(requestCount.get()).isZero();
    }

    private CohereRerankClient client(String apiKey) {
        return client(apiKey, 5, 4000);
    }

    private CohereRerankClient client(String apiKey, int topN, int timeoutMillis) {
        return new CohereRerankClient(
                WebClient.builder(),
                new CohereProperties(
                        apiKey, baseUrl() + "/v2", "rerank-v3.5", topN, timeoutMillis));
    }

    private String baseUrl() {
        InetSocketAddress address = server.getAddress();
        return "http://" + address.getAddress().getHostAddress() + ":" + address.getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        int attempt = requestCount.getAndIncrement();
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new RecordedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION),
                requestBody));

        CountDownLatch gate = firstRequestGate;
        if (attempt > 0 && gate != null) {
            gate.countDown();
        }
        if (attempt == 0 && gate != null) {
            await(gate);
        }
        if (attempt == 0 && firstResponseStatus != null) {
            respond(exchange, firstResponseStatus, "first attempt failed");
            return;
        }
        if (responseStatus != 200) {
            respond(exchange, responseStatus, responseBody == null ? "upstream exploded" : responseBody);
            return;
        }
        respond(exchange, 200, responseBody == null ? SUCCESS_BODY : responseBody);
    }

    private static void await(CountDownLatch gate) {
        try {
            gate.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static List<String> strings(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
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