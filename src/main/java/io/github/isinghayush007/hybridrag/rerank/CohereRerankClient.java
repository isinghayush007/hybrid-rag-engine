package io.github.isinghayush007.hybridrag.rerank;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.isinghayush007.hybridrag.diagnostics.ErrorSanitizer;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/** Reranks documents through the Cohere rerank API. */
@Component
public class CohereRerankClient {

    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final int HTTP_SERVER_ERROR = 500;
    private static final Comparator<RerankResult> RELEVANCE_ORDER =
            Comparator.comparingDouble(RerankResult::relevanceScore)
                    .reversed()
                    .thenComparingInt(RerankResult::index);

    private final WebClient webClient;
    private final String model;
    private final String apiKey;
    private final int topN;
    private final Duration timeout;

    public CohereRerankClient(WebClient.Builder webClientBuilder, CohereProperties properties) {
        this.webClient = webClientBuilder.clone().baseUrl(properties.baseUrl()).build();
        this.model = properties.model();
        this.apiKey = properties.apiKey();
        this.topN = properties.topN();
        this.timeout = Duration.ofMillis(properties.timeoutMillis());
    }

    public Mono<List<RerankResult>> rerank(String query, List<String> documents) {
        return rerank(query, documents, topN);
    }

    /** Reranks with an explicit depth while retaining the configured-topN convenience method. */
    public Mono<List<RerankResult>> rerank(String query, List<String> documents, int topN) {
        if (query == null || query.isBlank()) {
            return Mono.error(new IllegalArgumentException("Cohere rerank query must not be blank"));
        }
        if (documents == null || documents.isEmpty()) {
            return Mono.just(List.of());
        }
        if (topN < 1) {
            return Mono.error(new IllegalArgumentException("Cohere rerank topN must be positive"));
        }
        RerankRequest request = new RerankRequest(
                model, query, List.copyOf(documents), Math.min(topN, documents.size()));
        return Mono.defer(() -> send(request))
                .timeout(timeout)
                .retryWhen(Retry.max(1)
                        .filter(this::isRetryable)
                        .onRetryExhaustedThrow((retrySpec, signal) -> signal.failure()))
                .onErrorMap(TimeoutException.class, ignored -> new CohereRerankException(
                        "Cohere rerank request timed out after " + timeout.toMillis() + " ms"))
                .onErrorMap(WebClientRequestException.class, failure -> new CohereRerankException(
                        "Cohere rerank transport failure: " + ErrorSanitizer.rootCauseMessage(failure)))
                .onErrorMap(
                        failure -> failure instanceof RuntimeException
                                && !(failure instanceof CohereRerankException),
                        failure -> new CohereRerankException(
                                "Cohere rerank response could not be processed"));
    }

    private Mono<List<RerankResult>> send(RerankRequest request) {
        return webClient.post()
                .uri("/rerank")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(this::authorize)
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::toError)
                .bodyToMono(RerankResponse.class)
                .switchIfEmpty(Mono.error(
                        new CohereRerankException("Cohere rerank response did not contain results")))
                .map(response -> toResults(response, request.documents().size()));
    }

    private void authorize(HttpHeaders headers) {
        if (!apiKey.isBlank()) {
            headers.setBearerAuth(apiKey);
        }
    }

    private Mono<? extends Throwable> toError(ClientResponse response) {
        int status = response.statusCode().value();
        return response.releaseBody()
                .then(Mono.error(new CohereRerankException(
                        "Cohere rerank request failed with HTTP " + status, status)));
    }

    private boolean isRetryable(Throwable failure) {
        if (failure instanceof TimeoutException) {
            return true;
        }
        if (failure instanceof CohereRerankException rerankFailure) {
            Integer status = rerankFailure.statusCode();
            return status != null
                    && (status == HTTP_TOO_MANY_REQUESTS || status >= HTTP_SERVER_ERROR);
        }
        return false;
    }

    private List<RerankResult> toResults(RerankResponse response, int documentCount) {
        if (response == null || response.results() == null) {
            throw new CohereRerankException("Cohere rerank response did not contain results");
        }
        return response.results().stream()
                .map(result -> toResult(result, documentCount))
                .sorted(RELEVANCE_ORDER)
                .toList();
    }

    private RerankResult toResult(RerankResponseResult result, int documentCount) {
        if (result == null) {
            throw new CohereRerankException("Cohere rerank response contained a null result");
        }
        if (result.index() == null) {
            throw new CohereRerankException(
                    "Cohere rerank response contained a result without an index");
        }
        if (result.relevanceScore() == null) {
            throw new CohereRerankException(
                    "Cohere rerank response contained a result without a relevance score");
        }
        if (result.index() < 0 || result.index() >= documentCount) {
            throw new CohereRerankException(
                    "Cohere rerank response contained an invalid document index");
        }
        return new RerankResult(result.index(), result.relevanceScore());
    }

    private record RerankRequest(
            String model,
            String query,
            List<String> documents,
            @JsonProperty("top_n") int topN) {

        @Override
        public String toString() {
            return "RerankRequest[model=" + model + ", queryLength=" + query.length()
                    + ", documents=" + documents.size() + ", topN=" + topN + "]";
        }
    }

    private record RerankResponse(List<RerankResponseResult> results) {
    }

    private record RerankResponseResult(
            Integer index,
            @JsonProperty("relevance_score") Double relevanceScore) {
    }

    public static class CohereRerankException extends RuntimeException {

        private final Integer statusCode;

        public CohereRerankException(String message) {
            this(message, null);
        }

        CohereRerankException(String message, Integer statusCode) {
            super(message);
            this.statusCode = statusCode;
        }

        Integer statusCode() {
            return statusCode;
        }
    }
}