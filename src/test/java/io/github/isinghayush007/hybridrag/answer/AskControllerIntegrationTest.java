package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.rerank.CohereRerankClient;
import io.github.isinghayush007.hybridrag.rerank.RerankResult;
import io.github.isinghayush007.hybridrag.retrieval.HybridRetrievalService;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalResult;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalUnavailableException;
import io.github.isinghayush007.hybridrag.retrieval.RetrievedChunk;
import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AskControllerIntegrationTest extends PostgresIntegrationTestBase {

    private static final String QUESTION = "How does retrieval work?";
    private static final String CHUNK_ONE = "11111111-1111-1111-1111-111111111111";
    private static final String CHUNK_TWO = "22222222-2222-2222-2222-222222222222";

    @MockitoBean
    private HybridRetrievalService retrievalService;

    @MockitoBean
    private CohereRerankClient rerankClient;

    @MockitoBean
    private ClaudeAnswerClient answerClient;

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void answersWithCitationsAndTraceId() {
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE), chunk(CHUNK_TWO)));
        when(rerankClient.rerank(QUESTION, List.of("Sparse retrieval", "Dense retrieval")))
                .thenReturn(Mono.just(List.of(
                        new RerankResult(1, 0.95),
                        new RerankResult(0, 0.85))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "Qdrant stores dense vectors [" + CHUNK_TWO + "]. "
                                + "Lucene provides BM25 ranking [" + CHUNK_ONE + "].",
                        "claude-sonnet-5-6",
                        100,
                        20)));

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo(AnswerModels.ANSWERED)
                .jsonPath("$.traceId").value(traceId -> assertThat((String) traceId).isNotBlank())
                .jsonPath("$.degraded").isEmpty()
                .jsonPath("$.models.embedding").isEqualTo("text-embedding-3-small")
                .jsonPath("$.models.rerank").isEqualTo("rerank-v3.5")
                .jsonPath("$.models.answer").isEqualTo("claude-sonnet-5-6")
                .jsonPath("$.citations[0].chunkId").isEqualTo(CHUNK_TWO)
                .jsonPath("$.citations[0].sourceUri").isEqualTo("test://" + CHUNK_TWO)
                .jsonPath("$.citations[0].headingPath[1]").isEqualTo("Dense retrieval")
                .jsonPath("$.citations[0].pageNumber").isEqualTo(2)
                .jsonPath("$.citations[0].rerankScore").isEqualTo(0.95);
    }

    @Test
    void returnsStructuredAbstentionWhenRetrievalIsEmpty() {
        when(retrievalService.retrieve(QUESTION, 20)).thenReturn(retrieval());

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo(AnswerModels.ABSTAINED)
                .jsonPath("$.abstentionReason").isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE)
                .jsonPath("$.answer").value(answer -> assertThat(answer).isNull())
                .jsonPath("$.citations").isEmpty();
        verifyNoInteractions(rerankClient, answerClient);
    }

    @Test
    void rejectsBlankQuestions() {
        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"  \"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_REQUEST");
        verifyNoInteractions(retrievalService, rerankClient, answerClient);
    }

    @Test
    void rejectsMalformedJson() {
        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_REQUEST");
        verifyNoInteractions(retrievalService, rerankClient, answerClient);
    }

    @Test
    void rejectsOversizedQuestions() {
        String question = "a".repeat(4001);

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + question + "\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_REQUEST");
        verifyNoInteractions(retrievalService, rerankClient, answerClient);
    }

    @Test
    void returnsRetrievalDegradationWithAnswer() {
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("dense"), chunk(CHUNK_ONE)));
        when(rerankClient.rerank(QUESTION, List.of("Sparse retrieval")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.95))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "Lucene provides BM25 ranking [" + CHUNK_ONE + "].",
                        "claude-sonnet-5-6",
                        100,
                        20)));

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo(AnswerModels.ANSWERED)
                .jsonPath("$.degraded[0]").isEqualTo("dense")
                .jsonPath("$.citations[0].chunkId").isEqualTo(CHUNK_ONE);
    }

    @Test
    void mapsUnavailableRetrievalToServiceUnavailable() {
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(Mono.error(new RetrievalUnavailableException()));

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RETRIEVAL_UNAVAILABLE")
                .jsonPath("$.detail")
                .isEqualTo("Dense and sparse retrieval are both unavailable");
    }

    @Test
    void mapsClaudeTimeoutToGatewayTimeout() {
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE)));
        when(rerankClient.rerank(QUESTION, List.of("Sparse retrieval")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.error(new ClaudeTimeoutException()));

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isEqualTo(504)
                .expectBody()
                .jsonPath("$.code").isEqualTo("ANSWER_PROVIDER_TIMEOUT");
    }

    @Test
    void mapsClaudeProviderFailureToBadGateway() {
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE)));
        when(rerankClient.rerank(QUESTION, List.of("Sparse retrieval")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.error(new ClaudeProviderException(500)));

        webTestClient.post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\":\"" + QUESTION + "\"}")
                .exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.code").isEqualTo("ANSWER_PROVIDER_FAILURE");
    }

    private static RetrievedChunk chunk(String chunkId) {
        boolean dense = CHUNK_TWO.equals(chunkId);
        return new RetrievedChunk(
                chunkId,
                "doc-1",
                "version-1",
                dense ? "Dense retrieval" : "Sparse retrieval",
                0.25,
                "test://" + chunkId,
                List.of("Guide", dense ? "Dense retrieval" : "Sparse retrieval"),
                2);
    }

    private static Mono<RetrievalResult> retrieval(RetrievedChunk... chunks) {
        return retrieval(List.of(), chunks);
    }

    private static Mono<RetrievalResult> retrieval(
            List<String> degraded, RetrievedChunk... chunks) {
        return Mono.just(new RetrievalResult(List.of(chunks), degraded));
    }
}