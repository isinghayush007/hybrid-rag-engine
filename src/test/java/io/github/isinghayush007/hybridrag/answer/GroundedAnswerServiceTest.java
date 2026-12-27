package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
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
import io.github.isinghayush007.hybridrag.retrieval.RetrievalUnavailableException;
import io.github.isinghayush007.hybridrag.retrieval.RetrievedChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class GroundedAnswerServiceTest {

    private static final String QUESTION = "How does retrieval work?";
    private static final String CHUNK_ONE = "11111111-1111-1111-1111-111111111111";
    private static final String CHUNK_TWO = "22222222-2222-2222-2222-222222222222";
    private static final String CHUNK_THREE = "33333333-3333-3333-3333-333333333333";

    private final HybridRetrievalService retrievalService =
            Mockito.mock(HybridRetrievalService.class);
    private final CohereRerankClient rerankClient = Mockito.mock(CohereRerankClient.class);
    private final ClaudeAnswerClient answerClient = Mockito.mock(ClaudeAnswerClient.class);

    @Test
    void answersWithValidatedCitationsAndSourceMetadata() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse"), chunk(CHUNK_TWO, "Dense")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse", "Dense")))
                .thenReturn(Mono.just(List.of(
                        new RerankResult(1, 0.95),
                        new RerankResult(0, 0.85))));
        when(answerClient.generate(anyString(), anyString())).thenReturn(Mono.just(generated(
                "Qdrant stores dense vectors [" + CHUNK_TWO + "]. "
                        + "Lucene provides BM25 ranking [" + CHUNK_ONE + "].")));

        StepVerifier.create(service.ask(QUESTION, "trace-1"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.abstentionReason()).isNull();
                    assertThat(response.degraded()).isEmpty();
                    assertThat(response.traceId()).isEqualTo("trace-1");
                    assertThat(response.models())
                            .isEqualTo(new AnswerModels.ModelIds(
                                    "text-embedding-3-small", "rerank-v3.5", "claude-sonnet-5-6"));
                    assertThat(response.citations()).hasSize(2);
                    assertThat(response.citations().getFirst())
                            .satisfies(citation -> {
                                assertThat(citation.chunkId()).isEqualTo(CHUNK_TWO);
                                assertThat(citation.rank()).isEqualTo(1);
                                assertThat(citation.rerankScore()).isEqualTo(0.95);
                                assertThat(citation.sourceUri()).isEqualTo("test://" + CHUNK_TWO);
                                assertThat(citation.headingPath()).containsExactly("Guide", "Dense");
                                assertThat(citation.pageNumber()).isEqualTo(2);
                            });
                })
                .verifyComplete();
    }

    @Test
    void fallsBackToRrfOrderWhenRerankingFails() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(
                        chunk(CHUNK_ONE, "One"),
                        chunk(CHUNK_TWO, "Two"),
                        chunk(CHUNK_THREE, "Three")));
        when(rerankClient.rerank(QUESTION, List.of("One", "Two", "Three")))
                .thenReturn(Mono.error(new CohereRerankClient.CohereRerankException("rerank down")));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("The answer uses the first source [" + CHUNK_ONE + "].")));

        StepVerifier.create(service.ask(QUESTION, "trace-2"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.degraded()).containsExactly("rerank");
                    assertThat(response.citations()).singleElement().satisfies(citation -> {
                        assertThat(citation.chunkId()).isEqualTo(CHUNK_ONE);
                        assertThat(citation.rank()).isEqualTo(1);
                        assertThat(citation.rerankScore()).isNull();
                    });
                })
                .verifyComplete();
    }

    @Test
    void abstainsWhenRetrievalIsEmpty() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20)).thenReturn(retrieval());

        StepVerifier.create(service.ask(QUESTION, "trace-3"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                    assertThat(response.citations()).isEmpty();
                })
                .verifyComplete();
        verifyNoInteractions(rerankClient, answerClient);
    }

    @Test
    void abstainsWhenTopRerankScoreIsBelowEvidenceThreshold() {
        GroundedAnswerService service = service(0.8, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.79))));

        StepVerifier.create(service.ask(QUESTION, "trace-4"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                })
                .verifyComplete();
        verifyNoInteractions(answerClient);
    }

    @Test
    void repairsInvalidCitationsOnce() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(
                        Mono.just(generated("Unsupported [" + CHUNK_TWO + "].")),
                        Mono.just(generated("Supported [" + CHUNK_ONE + "].")));

        StepVerifier.create(service.ask(QUESTION, "trace-5"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.answer()).contains(CHUNK_ONE);
                    assertThat(response.citations()).singleElement()
                            .satisfies(citation -> assertThat(citation.chunkId()).isEqualTo(CHUNK_ONE));
                })
                .verifyComplete();
        verify(answerClient, times(2)).generate(anyString(), anyString());
    }

    @Test
    void abstainsWhenRepairStillHasInvalidCitations() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(
                        Mono.just(generated("Unsupported [" + CHUNK_TWO + "].")),
                        Mono.just(generated("Still unsupported [" + CHUNK_TWO + "].")));

        StepVerifier.create(service.ask(QUESTION, "trace-6"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason()).isEqualTo(AnswerModels.INVALID_CITATIONS);
                    assertThat(response.answer()).isNull();
                    assertThat(response.citations()).isEmpty();
                })
                .verifyComplete();
        verify(answerClient, times(2)).generate(anyString(), anyString());
    }

    @Test
    void abstainsWhenModelReportsInsufficientEvidence() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("INSUFFICIENT_EVIDENCE")));

        StepVerifier.create(service.ask(QUESTION, "trace-7"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                })
                .verifyComplete();
        verify(answerClient, times(1)).generate(anyString(), anyString());
    }

    @Test
    void propagatesAnswerProviderFailures() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.error(new IllegalStateException("provider down")));

        StepVerifier.create(service.ask(QUESTION, "trace-8"))
                .expectError(IllegalStateException.class)
                .verify();
    }

    @Test
    void abstainsWhenRerankReturnsNoResults() {
        GroundedAnswerService service = service(0.8, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse"))).thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.ask(QUESTION, "trace-empty-rerank"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                    assertThat(response.degraded()).isEmpty();
                })
                .verifyComplete();
        verifyNoInteractions(answerClient);
    }

    @Test
    void deduplicatesRepeatedRerankResults() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(
                        new RerankResult(0, 0.9),
                        new RerankResult(0, 0.8))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("Supported [" + CHUNK_ONE + "].")));

        StepVerifier.create(service.ask(QUESTION, "trace-dedupe"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.citations()).hasSize(1);
                    assertThat(response.citations().getFirst().rerankScore()).isEqualTo(0.9);
                })
                .verifyComplete();
    }

    @Test
    void recognizesModelAbstentionWithPunctuation() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("INSUFFICIENT_EVIDENCE.")));

        StepVerifier.create(service.ask(QUESTION, "trace-sentinel-punctuation"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                })
                .verifyComplete();
        verify(answerClient, times(1)).generate(anyString(), anyString());
    }

    @Test
    void recognizesModelAbstentionEvenIfItIncludesACitation() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("INSUFFICIENT_EVIDENCE [" + CHUNK_ONE + "]")));

        StepVerifier.create(service.ask(QUESTION, "trace-sentinel-citation"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                })
                .verifyComplete();
        verify(answerClient, times(1)).generate(anyString(), anyString());
    }

    @Test
    void propagatesRetrievalUnavailable() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(Mono.error(new RetrievalUnavailableException()));

        StepVerifier.create(service.ask(QUESTION, "trace-unavailable"))
                .expectError(RetrievalUnavailableException.class)
                .verify();
        verifyNoInteractions(rerankClient, answerClient);
    }

    @Test
    void combinesRetrievalAndRerankDegradation() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("dense"), chunk(CHUNK_ONE, "One")));
        when(rerankClient.rerank(QUESTION, List.of("One")))
                .thenReturn(Mono.error(new CohereRerankClient.CohereRerankException("rerank down")));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("The answer uses the first source [" + CHUNK_ONE + "]")));

        StepVerifier.create(service.ask(QUESTION, "trace-combined"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.degraded()).containsExactly("dense", "rerank");
                })
                .verifyComplete();
    }

    @Test
    void deduplicatesCombinedDegradation() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("dense", "rerank"), chunk(CHUNK_ONE, "One")));
        when(rerankClient.rerank(QUESTION, List.of("One")))
                .thenReturn(Mono.error(new CohereRerankClient.CohereRerankException("rerank down")));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("The answer uses the first source [" + CHUNK_ONE + "]")));

        StepVerifier.create(service.ask(QUESTION, "trace-dedupe-degraded"))
                .assertNext(response -> assertThat(response.degraded())
                        .containsExactly("dense", "rerank"))
                .verifyComplete();
    }

    @Test
    void keepsRetrievalDegradationWhenRerankSucceeds() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("sparse"), chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.9))));
        when(answerClient.generate(anyString(), anyString()))
                .thenReturn(Mono.just(generated("Supported [" + CHUNK_ONE + "]")));

        StepVerifier.create(service.ask(QUESTION, "trace-sparse-reranked"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ANSWERED);
                    assertThat(response.degraded()).containsExactly("sparse");
                    assertThat(response.citations().getFirst().rerankScore()).isEqualTo(0.9);
                })
                .verifyComplete();
    }

    @Test
    void appliesEvidenceThresholdWhenOnlyRetrievalIsDegraded() {
        GroundedAnswerService service = service(0.8, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("dense"), chunk(CHUNK_ONE, "Sparse")));
        when(rerankClient.rerank(QUESTION, List.of("Sparse")))
                .thenReturn(Mono.just(List.of(new RerankResult(0, 0.79))));

        StepVerifier.create(service.ask(QUESTION, "trace-degraded-threshold"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                    assertThat(response.degraded()).containsExactly("dense");
                })
                .verifyComplete();
        verifyNoInteractions(answerClient);
    }

    @Test
    void abstainsWithRetrievalDegradationWhenNoCandidates() {
        GroundedAnswerService service = service(0.0, 1.0);
        when(retrievalService.retrieve(QUESTION, 20))
                .thenReturn(retrieval(List.of("dense")));

        StepVerifier.create(service.ask(QUESTION, "trace-degraded-empty"))
                .assertNext(response -> {
                    assertThat(response.status()).isEqualTo(AnswerModels.ABSTAINED);
                    assertThat(response.abstentionReason())
                            .isEqualTo(AnswerModels.INSUFFICIENT_EVIDENCE);
                    assertThat(response.degraded()).containsExactly("dense");
                })
                .verifyComplete();
        verifyNoInteractions(rerankClient, answerClient);
    }

    @Test
    void rejectsBlankQuestions() {
        GroundedAnswerService service = service(0.0, 1.0);

        StepVerifier.create(service.ask("  ", "trace-9"))
                .expectError(IllegalArgumentException.class)
                .verify();
        verifyNoInteractions(retrievalService, rerankClient, answerClient);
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

    private static GeneratedAnswer generated(String text) {
        return new GeneratedAnswer(text, "claude-sonnet-5-6", 10, 5);
    }

    private static Mono<RetrievalResult> retrieval(RetrievedChunk... chunks) {
        return retrieval(List.of(), chunks);
    }

    private static Mono<RetrievalResult> retrieval(
            List<String> degraded, RetrievedChunk... chunks) {
        return Mono.just(new RetrievalResult(List.of(chunks), degraded));
    }
}