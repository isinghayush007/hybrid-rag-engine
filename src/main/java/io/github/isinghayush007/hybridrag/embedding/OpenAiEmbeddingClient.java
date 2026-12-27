package io.github.isinghayush007.hybridrag.embedding;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Creates embeddings through the OpenAI embeddings API, batching at most 100 inputs per request. */
@Component
public class OpenAiEmbeddingClient {

    private static final int BATCH_SIZE = 100;

    private final WebClient webClient;
    private final String model;
    private final String apiKey;

    public OpenAiEmbeddingClient(
            WebClient.Builder webClientBuilder,
            RagProperties ragProperties,
            OpenAiProperties openAiProperties) {
        this.webClient = webClientBuilder.clone().baseUrl(openAiProperties.baseUrl()).build();
        this.model = ragProperties.embedding().model();
        this.apiKey = openAiProperties.apiKey();
    }

    public Mono<List<float[]>> embed(List<String> texts) {
        if (texts.isEmpty()) {
            return Mono.just(List.of());
        }
        return Flux.fromIterable(batches(texts))
                .concatMap(this::embedBatch)
                .collectList();
    }

    private Flux<float[]> embedBatch(List<String> batch) {
        return webClient.post()
                .uri("/embeddings")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(this::authorize)
                .bodyValue(new EmbeddingRequest(model, batch))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::toError)
                .bodyToMono(EmbeddingResponse.class)
                .switchIfEmpty(Mono.error(new OpenAiEmbeddingException(
                        "OpenAI embeddings response was empty")))
                .flatMapMany(OpenAiEmbeddingClient::toEmbeddings);
    }

    private static Flux<float[]> toEmbeddings(EmbeddingResponse response) {
        if (response.data() == null) {
            return Flux.error(new OpenAiEmbeddingException(
                    "OpenAI embeddings response did not contain data"));
        }
        return Flux.fromIterable(response.data())
                .map(OpenAiEmbeddingClient::toEmbedding);
    }

    private static float[] toEmbedding(Embedding embedding) {
        if (embedding == null || embedding.embedding() == null) {
            throw new OpenAiEmbeddingException(
                    "OpenAI embeddings response contained an entry without a vector");
        }
        return embedding.embedding();
    }

    private void authorize(HttpHeaders headers) {
        if (!apiKey.isBlank()) {
            headers.setBearerAuth(apiKey);
        }
    }

    private Mono<? extends Throwable> toError(ClientResponse response) {
        int status = response.statusCode().value();
        return response.releaseBody()
                .then(Mono.error(new OpenAiEmbeddingException(
                        "OpenAI embeddings request failed with HTTP " + status)));
    }

    private static List<List<String>> batches(List<String> texts) {
        return IntStream.iterate(0, start -> start < texts.size(), start -> start + BATCH_SIZE)
                .mapToObj(start -> List.copyOf(texts.subList(start, Math.min(start + BATCH_SIZE, texts.size()))))
                .toList();
    }

    record EmbeddingRequest(String model, List<String> input) {
    }

    record EmbeddingResponse(List<Embedding> data) {
    }

    record Embedding(float[] embedding) {
    }

    public static class OpenAiEmbeddingException extends RuntimeException {

        public OpenAiEmbeddingException(String message) {
            super(message);
        }
    }
}