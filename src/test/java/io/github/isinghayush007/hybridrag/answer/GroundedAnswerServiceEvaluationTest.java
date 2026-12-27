package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.rerank.CohereProperties;
import io.github.isinghayush007.hybridrag.rerank.CohereRerankClient;
import io.github.isinghayush007.hybridrag.rerank.RerankResult;
import io.github.isinghayush007.hybridrag.retrieval.HybridRetrievalService;
import io.github.isinghayush007.hybridrag.retrieval.RetrievalResult;
import io.github.isinghayush007.hybridrag.retrieval.RetrievedChunk;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class GroundedAnswerServiceEvaluationTest {

    private static final String QUESTION = "How does retrieval work?";

    private final HybridRetrievalService retrievalService =
            Mockito.mock(HybridRetrievalService.class);
    private final CohereRerankClient rerankClient = Mockito.mock(CohereRerankClient.class);
    private final ClaudeAnswerClient answerClient = Mockito.mock(ClaudeAnswerClient.class);

    @Test
    void exposesDepthTenRetrievalRankingAndProductionTopNContext() {
        GroundedAnswerService service = service(0.0, 1.0);
        List<RetrievedChunk> candidates = new ArrayList<>();
        for (int index = 1; index <= 12; index++) {
            candidates.add(chunk("chunk-" + index, "text-" + index));
        }
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(Mono.just(new RetrievalResult(candidates, List.of())));
        when(rerankClient.rerank(
                        QUESTION, candidates.stream().map(RetrievedChunk::text).toList(), 10))
                .thenReturn(Mono.just(List.of(
                        new RerankResult(11, 0.99),
                        new RerankResult(0, 0.90),
                        new RerankResult(5, 0.80),
                        new RerankResult(2, 0.70),
                        new RerankResult(9, 0.60),
                        new RerankResult(1, 0.50),
                        new RerankResult(3, 0.40),
                        new RerankResult(4, 0.30),
                        new RerankResult(6, 0.20),
                        new RerankResult(7, 0.10))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "Dense retrieval uses chunk-12 [chunk-12].",
                        "claude-sonnet-5-6",
                        100,
                        20)));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-eval"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(execution.retrievedChunkIds())
                            .containsExactly(
                                    "chunk-12", "chunk-1", "chunk-6", "chunk-3", "chunk-10",
                                    "chunk-2", "chunk-4", "chunk-5", "chunk-7", "chunk-8");
                    assertThat(execution.contextPassages()).hasSize(5);
                    assertThat(execution.contextPassages().getFirst())
                            .startsWith("Passage 1\nchunk_id: chunk-12\n")
                            .contains("text:\ntext-12");
                    assertThat(execution.contextPassages().get(1))
                            .contains("chunk_id: chunk-1\n");
                    assertThat(execution.answerModel()).isEqualTo("claude-sonnet-5-6");
                    assertThat(execution.inputTokens()).isEqualTo(100);
                    assertThat(execution.outputTokens()).isEqualTo(20);
                    assertThat(execution.generationCalls()).isEqualTo(1);
                    assertThat(execution.rerankCalls()).isEqualTo(1);
                    assertThat(execution.degraded()).isEmpty();
                })
                .verifyComplete();

        // Evaluation reranks the production 20-candidate pool at depth 10 for metrics.
        verify(retrievalService).retrieve(QUESTION, 20);
        verify(rerankClient).rerank(
                QUESTION, candidates.stream().map(RetrievedChunk::text).toList(), 10);
    }

    @Test
    void sumsInitialAndRepairTokensAndCountsGenerationCalls() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk("chunk-1", "One")));
        when(rerankClient.rerank(QUESTION, List.of("One"), 10))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(
                        Mono.just(new GeneratedAnswer(
                                "Unsupported [chunk-2].", "model-first", 100, 20)),
                        Mono.just(new GeneratedAnswer(
                                "Supported [chunk-1].", "model-final", 30, 5)));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-repair"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(execution.response().answer()).isEqualTo("Supported [chunk-1].");
                    assertThat(execution.answerModel()).isEqualTo("model-final");
                    assertThat(execution.inputTokens()).isEqualTo(130);
                    assertThat(execution.outputTokens()).isEqualTo(25);
                    assertThat(execution.generationCalls()).isEqualTo(2);
                    assertThat(execution.rerankCalls()).isEqualTo(1);
                    assertThat(execution.contextPassages()).hasSize(1);
                })
                .verifyComplete();
        verify(answerClient, Mockito.times(2)).generate(anyString(), anyString());
    }

    @Test
    void askDelegatesThroughTheSameExecutionAndKeepsItsContract() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk("chunk-1", "One")));
        when(rerankClient.rerank(QUESTION, List.of("One")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "Supported [chunk-1].", "claude-sonnet-5-6", 10, 5)));

        StepVerifier.create(service.ask(QUESTION, "trace-ask"))
                .assertNext(response -> {
                    assertThat(response).isInstanceOf(AskResponse.class);
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.answer()).isEqualTo("Supported [chunk-1].");
                    assertThat(response.traceId()).isEqualTo("trace-ask");
                    assertThat(response.models().answer()).isEqualTo("claude-sonnet-5-6");
                    assertThat(response.citations()).singleElement()
                            .satisfies(citation -> assertThat(citation.chunkId())
                                    .isEqualTo("chunk-1"));
                })
                .verifyComplete();
    }

    @Test
    void emptyRetrievalHasNoRerankGenerationOrContext() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(Mono.just(new RetrievalResult(List.of(), List.of("dense"))));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-empty"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(execution.retrievedChunkIds()).isEmpty();
                    assertThat(execution.contextPassages()).isEmpty();
                    assertThat(execution.answerModel()).isNull();
                    assertThat(execution.inputTokens()).isZero();
                    assertThat(execution.outputTokens()).isZero();
                    assertThat(execution.generationCalls()).isZero();
                    assertThat(execution.rerankCalls()).isZero();
                    assertThat(execution.degraded()).containsExactly("dense");
                })
                .verifyComplete();
        verifyNoInteractions(rerankClient, answerClient);
    }

    @Test
    void rerankFallbackKeepsDegradationAndCapsContextAtProductionTopN() {
        GroundedAnswerService service = service(0.0, 1.0);
        List<RetrievedChunk> candidates = new ArrayList<>();
        for (int index = 1; index <= 7; index++) {
            candidates.add(chunk("chunk-" + index, "text-" + index));
        }
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(Mono.just(new RetrievalResult(candidates, List.of("dense"))));
        when(rerankClient.rerank(
                        QUESTION, candidates.stream().map(RetrievedChunk::text).toList(), 10))
                .thenReturn(Mono.error(
                        new CohereRerankClient.CohereRerankException("rerank down")));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "Supported [chunk-1].", "claude-sonnet-5-6", 10, 5)));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-fallback"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(execution.degraded()).containsExactly("dense", "rerank");
                    assertThat(execution.retrievedChunkIds()).hasSize(7);
                    assertThat(execution.contextPassages()).hasSize(5);
                    assertThat(execution.contextPassages().getFirst())
                            .contains("chunk_id: chunk-1\n");
                    assertThat(execution.rerankCalls()).isEqualTo(1);
                    assertThat(execution.generationCalls()).isEqualTo(1);
                })
                .verifyComplete();
    }

    @Test
    void modelAbstentionStillReportsGenerationTokensAndContext() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk("chunk-1", "One")));
        when(rerankClient.rerank(QUESTION, List.of("One"), 10))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "INSUFFICIENT_EVIDENCE", "claude-sonnet-5-6", 42, 3)));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-model-abstention"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(execution.response().abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                    assertThat(execution.contextPassages()).hasSize(1);
                    assertThat(execution.answerModel()).isEqualTo("claude-sonnet-5-6");
                    assertThat(execution.inputTokens()).isEqualTo(42);
                    assertThat(execution.outputTokens()).isEqualTo(3);
                    assertThat(execution.generationCalls()).isEqualTo(1);
                })
                .verifyComplete();
    }

    @Test
    void evidenceThresholdAbstentionCountsRerankButNoGeneration() {
        GroundedAnswerService service = service(0.8, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk("chunk-1", "One")));
        when(rerankClient.rerank(QUESTION, List.of("One"), 10))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.79))));

        StepVerifier.create(service.askForEvaluation(QUESTION, "trace-threshold"))
                .assertNext(execution -> {
                    assertThat(execution.response().status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(execution.rerankCalls()).isEqualTo(1);
                    assertThat(execution.generationCalls()).isZero();
                    assertThat(execution.contextPassages()).isEmpty();
                })
                .verifyComplete();
        verifyNoInteractions(answerClient);
    }

    private GroundedAnswerService service(double evidenceThreshold, double coverageThreshold) {
        return new GroundedAnswerService(
                retrievalService,
                rerankClient,
                answerClient,
                new CitationValidator(),
                new GroundedAnswerProperties(evidenceThreshold, coverageThreshold),
                new RagProperties(
                        new RagProperties.Storage("./data/documents"),
                        new RagProperties.Chunking(400, 60),
                        new RagProperties.Embedding("text-embedding-3-small", 1536),
                        new RagProperties.Qdrant("http://localhost:6333", "document_chunks_v1"),
                        new RagProperties.Upload(26214400),
                        new RagProperties.Ingestion(4, 100)),
                new CohereProperties("", "http://localhost", "rerank-v3.5", 5, 4000),
                new ClaudeProperties(
                        "", "http://localhost", "claude-sonnet-5-6", 1200, 30000));
    }

    private static RetrievedChunk chunk(String chunkId, String text) {
        return new RetrievedChunk(
                chunkId,
                "doc-1",
                "version-1",
                text,
                0.25,
                "test://" + chunkId,
                List.of("Guide", text),
                2);
    }

    private static Mono<RetrievalResult> retrieval(RetrievedChunk... chunks) {
        return Mono.just(new RetrievalResult(List.of(chunks), List.of()));
    }
}