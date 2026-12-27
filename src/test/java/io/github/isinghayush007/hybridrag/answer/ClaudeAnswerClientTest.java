package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import reactor.test.StepVerifier;

class ClaudeAnswerClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String SUCCESS_RESPONSE = """
            {
              "id": "msg_test",
              "type": "message",
              "role": "assistant",
              "model": "claude-sonnet-5-6",
              "content": [
                {"type": "thinking", "thinking": "hidden reasoning", "signature": "sig"},
                {"type": "text", "text": "Hello "},
                {"type": "text", "text": "world"}
              ],
              "stop_reason": "end_turn",
              "stop_sequence": null,
              "usage": {"input_tokens": 123, "output_tokens": 45}
            }
            """;
    private static final String ERROR_RESPONSE = """
            {
              "type": "error",
              "error": {"type": "api_error", "message": "upstream exploded sk-test-secret"},
              "request_id": "req_test"
            }
            """;

    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private final Queue<Integer> responseStatuses = new ConcurrentLinkedQueue<>();

    private HttpServer server;
    private volatile CountDownLatch responseGate;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/messages", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (responseGate != null) {
            responseGate.countDown();
        }
        server.stop(0);
    }

    @Test
    void sendsExpectedRequestAndExtractsTextAndUsage() {
        try (ClaudeAnswerClient client = client("sk-test-secret", 1_000)) {
            StepVerifier.create(client.generate("You are helpful.", "What is RAG?"))
                    .assertNext(answer -> {
                        assertThat(answer.text()).isEqualTo("Hello world");
                        assertThat(answer.model()).isEqualTo("claude-sonnet-5-6");
                        assertThat(answer.inputTokens()).isEqualTo(123);
                        assertThat(answer.outputTokens()).isEqualTo(45);
                    })
                    .verifyComplete();
        }

        assertThat(requests).hasSize(1);
        RecordedRequest request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/messages");
        assertThat(request.apiKey()).isEqualTo("sk-test-secret");

        JsonNode body = json(request.body());
        assertThat(body.get("model").asText()).isEqualTo("claude-sonnet-5-6");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(1200);
        assertThat(body.get("system").asText()).isEqualTo("You are helpful.");
        assertThat(body.get("messages")).hasSize(1);
        assertThat(body.get("messages").get(0).get("role").asText()).isEqualTo("user");
        assertThat(messageText(body.get("messages").get(0))).isEqualTo("What is RAG?");
        assertThat(body.get("thinking").get("type").asText()).isEqualTo("adaptive");
        assertThat(body.has("temperature")).isFalse();
        assertThat(body.has("top_p")).isFalse();
        assertThat(body.has("top_k")).isFalse();
    }

    @Test
    void overloadPinsModelAndMaxTokensForThatCall() {
        try (ClaudeAnswerClient client = client("sk-test-secret", 1_000)) {
            StepVerifier.create(client.generate(
                            "claude-haiku-judge", 77, "Judge system.", "Judge this."))
                    .assertNext(answer -> assertThat(answer.text()).isEqualTo("Hello world"))
                    .verifyComplete();
        }

        assertThat(requests).hasSize(1);
        JsonNode body = json(requests.getFirst().body());
        assertThat(body.get("model").asText()).isEqualTo("claude-haiku-judge");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(77);
        assertThat(body.get("system").asText()).isEqualTo("Judge system.");
        assertThat(messageText(body.get("messages").get(0))).isEqualTo("Judge this.");
    }

    @Test
    void blankApiKeyFailsWithoutCallingApi() {
        try (ClaudeAnswerClient client = client("  ", 1_000)) {
            StepVerifier.create(client.generate("system", "user"))
                    .expectErrorSatisfies(error -> {
                        assertThat(error).isInstanceOf(ClaudeAnswerException.class);
                        assertThat(error.getMessage()).isEqualTo("Claude API key is not configured");
                    })
                    .verify();
        }

        assertThat(requestCount.get()).isZero();
    }

    @Test
    void http400IsNotRetriedAndDoesNotLeakSensitiveData() {
        responseStatuses.add(400);
        try (ClaudeAnswerClient client = client("sk-test-secret", 1_000)) {
            StepVerifier.create(client.generate("confidential system prompt", "private document text"))
                    .expectErrorSatisfies(error -> {
                        assertThat(error).isInstanceOf(ClaudeProviderException.class);
                        assertThat(((ClaudeProviderException) error).statusCode()).isEqualTo(400);
                        assertThat(error.getMessage())
                                .contains("400")
                                .doesNotContain("upstream exploded")
                                .doesNotContain("sk-test-secret")
                                .doesNotContain("confidential system prompt")
                                .doesNotContain("private document text");
                        assertThat(error).hasNoCause();
                    })
                    .verify();
        }

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void http429IsRetriedOnce() {
        responseStatuses.add(429);
        responseStatuses.add(200);
        try (ClaudeAnswerClient client = client("sk-test-secret", 1_000)) {
            StepVerifier.create(client.generate("system", "user"))
                    .assertNext(answer -> assertThat(answer.text()).isEqualTo("Hello world"))
                    .verifyComplete();
        }

        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void http500IsRetriedOnce() {
        responseStatuses.add(500);
        responseStatuses.add(200);
        try (ClaudeAnswerClient client = client("sk-test-secret", 1_000)) {
            StepVerifier.create(client.generate("system", "user"))
                    .assertNext(answer -> assertThat(answer.text()).isEqualTo("Hello world"))
                    .verifyComplete();
        }

        assertThat(requestCount.get()).isEqualTo(2);
    }

    @Test
    void timeoutIsNotRetried() {
        responseGate = new CountDownLatch(1);
        try (ClaudeAnswerClient client = client("sk-test-secret", 75)) {
            StepVerifier.create(client.generate("system", "user"))
                    .expectErrorSatisfies(error -> {
                        assertThat(error).isInstanceOf(ClaudeTimeoutException.class);
                        assertThat(error.getMessage()).isEqualTo("Claude request timed out");
                        assertThat(error).hasNoCause();
                    })
                    .verify(Duration.ofSeconds(3));
        }

        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void propertiesRejectInvalidValuesAndDefaultBlankOptionalValues() {
        ClaudeProperties defaults = new ClaudeProperties(null, null, "model", 1, 1);
        assertThat(defaults.apiKey()).isEmpty();
        assertThat(defaults.baseUrl()).isEqualTo("https://api.anthropic.com");

        assertThatThrownBy(() -> new ClaudeProperties("", "https://api.anthropic.com", " ", 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClaudeProperties("", "https://api.anthropic.com", "model", 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClaudeProperties("", "https://api.anthropic.com", "model", 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private ClaudeAnswerClient client(String apiKey, long timeoutMillis) {
        return new ClaudeAnswerClient(new ClaudeProperties(
                apiKey,
                baseUrl(),
                "claude-sonnet-5-6",
                1200,
                timeoutMillis));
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
                exchange.getRequestHeaders().getFirst("x-api-key"),
                requestBody));

        CountDownLatch gate = responseGate;
        if (gate != null) {
            try {
                if (!gate.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("Timed out waiting to release response");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException(exception);
            }
        }

        Integer configuredStatus = responseStatuses.poll();
        int status = configuredStatus == null ? 200 : configuredStatus;
        if (status == 200) {
            respond(exchange, status, SUCCESS_RESPONSE);
        } else {
            respond(exchange, status, ERROR_RESPONSE);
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

    private static String messageText(JsonNode message) {
        JsonNode content = message.get("content");
        if (content.isTextual()) {
            return content.asText();
        }
        return content.get(0).get("text").asText();
    }

    private static JsonNode json(String body) {
        try {
            return OBJECT_MAPPER.readTree(body);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record RecordedRequest(String method, String path, String apiKey, String body) {
    }
}