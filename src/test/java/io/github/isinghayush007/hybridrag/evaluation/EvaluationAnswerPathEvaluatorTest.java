package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.answer.AnswerExecution;
import io.github.isinghayush007.hybridrag.answer.AnswerModels;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.Citation;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.ModelIds;
import io.github.isinghayush007.hybridrag.answer.GroundedAnswerService;
import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class EvaluationAnswerPathEvaluatorTest {

    private static final String QUESTION = "How long is a reset link valid?";
    private static final String GOLD = "Reset links expire after 20 minutes.";
    private static final String TRACE = "trace-eval";
    private static final List<String> CONTEXT = List.of(
            "Passage 1\nchunk_id: chunk-1\ntext:\nReset links expire after 20 minutes.");

    private final GroundedAnswerService answerService =
            Mockito.mock(GroundedAnswerService.class);
    private final EvaluationJudgeClient judgeClient =
            Mockito.mock(EvaluationJudgeClient.class);

    @Test
    void producesAnswerMetricsAndKeepsJudgeCostSeparate() {
        AnswerExecution execution = answeredExecution();
        JudgeAssessment assessment = new JudgeAssessment(
                0.9, 0.8, "Supported.", "judge-model", 50, 10, "a".repeat(64));
        when(answerService.askForEvaluation(QUESTION, TRACE))
                .thenReturn(Mono.just(execution));
        when(judgeClient.judge(QUESTION, GOLD, "Reset links expire after 20 minutes [chunk-1].",
                CONTEXT))
                .thenReturn(Mono.just(assessment));
        EvaluationAnswerPathEvaluator evaluator = evaluator(
                Map.of(
                        "answer-model", new ModelPrice(1.0, 2.0),
                        "judge-model", new ModelPrice(3.0, 4.0)),
                0.10);
        GoldenExample example = new GoldenExample(
                QUESTION, GOLD, List.of("chunk-1"), "policy", true);

        StepVerifier.create(evaluator.evaluate(example, TRACE))
                .assertNext(result -> {
                    assertThat(result.execution()).isSameAs(execution);
                    assertThat(result.judge()).isSameAs(assessment);
                    assertThat(result.latencyMs()).isNotNegative();
                    assertThat(result.judgeLatencyMs()).isNotNegative();
                    assertThat(result.answerCostUsd()).isCloseTo(0.10014, within(1e-12));
                    assertThat(result.judgeCostUsd()).isCloseTo(0.00019, within(1e-12));
                    assertThat(result.answerCorrectness()).isEqualTo(0.9);
                    assertThat(result.faithfulness()).isEqualTo(0.8);
                    assertThat(result.judgePromptSha256()).isEqualTo("a".repeat(64));

                    QuestionEvaluation row = result.toQuestionEvaluation(example);
                    assertThat(row.outcome()).isEqualTo(AnswerOutcome.ANSWERED);
                    assertThat(row.answer()).isEqualTo(
                            "Reset links expire after 20 minutes [chunk-1].");
                    assertThat(row.retrievedChunkIds()).hasSize(10);
                    assertThat(row.recallAt10()).isEqualTo(1.0);
                    assertThat(row.ndcgAt10()).isEqualTo(1.0);
                    assertThat(row.citedChunkIds()).containsExactly("chunk-1");
                    assertThat(row.citationAccuracy()).isEqualTo(1.0);
                    assertThat(row.answerCorrectness()).isEqualTo(0.9);
                    assertThat(row.faithfulness()).isEqualTo(0.8);
                    assertThat(row.answerModel()).isEqualTo("answer-model");
                    assertThat(row.inputTokens()).isEqualTo(100);
                    assertThat(row.outputTokens()).isEqualTo(20);
                    assertThat(row.estimatedCostUsd()).isCloseTo(0.10014, within(1e-12));
                    assertThat(row.degraded()).containsExactly("rerank");
                    assertThat(row.abstentionCorrect()).isTrue();
                })
                .verifyComplete();

        verify(answerService).askForEvaluation(QUESTION, TRACE);
        verify(judgeClient).judge(
                QUESTION, GOLD, "Reset links expire after 20 minutes [chunk-1].", CONTEXT);
    }

    @Test
    void abstentionSkipsJudgeAndKeepsAnswerCostSeparate() {
        AskResponse response = new AskResponse(
                AnswerModels.ABSTAINED,
                null,
                AnswerModels.INSUFFICIENT_EVIDENCE,
                List.of(),
                List.of("dense"),
                new ModelIds("embed", "rerank", "answer"),
                TRACE);
        AnswerExecution execution = new AnswerExecution(
                response, List.of(), List.of(), null, 0, 0, 0, 0, List.of("dense"));
        when(answerService.askForEvaluation(QUESTION, TRACE))
                .thenReturn(Mono.just(execution));
        EvaluationAnswerPathEvaluator evaluator = evaluator(Map.of(), 0.50);
        GoldenExample example = new GoldenExample(
                QUESTION, null, List.of(), "unanswerable", false);

        StepVerifier.create(evaluator.evaluate(example, TRACE))
                .assertNext(result -> {
                    assertThat(result.judge()).isNull();
                    assertThat(result.answerCostUsd()).isZero();
                    assertThat(result.judgeCostUsd()).isZero();
                    assertThat(result.answerCorrectness()).isNull();
                    assertThat(result.faithfulness()).isNull();
                    assertThat(result.judgePromptSha256()).isNull();

                    QuestionEvaluation row = result.toQuestionEvaluation(example);
                    assertThat(row.outcome()).isEqualTo(AnswerOutcome.ABSTAINED);
                    assertThat(row.abstentionCorrect()).isTrue();
                    assertThat(row.recallAt10()).isNull();
                    assertThat(row.citationAccuracy()).isNull();
                    assertThat(row.answerCorrectness()).isNull();
                    assertThat(row.faithfulness()).isNull();
                })
                .verifyComplete();
        verifyNoInteractions(judgeClient);
    }

    @Test
    void pinnedModelIdsAreUsedForCostWhenProviderReturnsAliases() {
        AnswerExecution execution = new AnswerExecution(
                answeredExecution().response(),
                List.of("chunk-1"),
                CONTEXT,
                "answer-model-2026-01-01",
                100,
                20,
                1,
                1,
                List.of());
        when(answerService.askForEvaluation(QUESTION, TRACE))
                .thenReturn(Mono.just(execution));
        when(judgeClient.judge(eq(QUESTION), eq(GOLD), eq(
                        "Reset links expire after 20 minutes [chunk-1]."), eq(CONTEXT)))
                .thenReturn(Mono.just(new JudgeAssessment(
                        0.9, 0.8, "Supported.", "judge-model-2026-01-01",
                        50, 10, "a".repeat(64))));
        EvaluationAnswerPathEvaluator evaluator = new EvaluationAnswerPathEvaluator(
                answerService,
                judgeClient,
                new EvaluationCostCalculator(
                        Map.of(
                                "answer-model", new ModelPrice(1.0, 2.0),
                                "judge-model", new ModelPrice(3.0, 4.0)),
                        0.10),
                "answer-model",
                "judge-model");

        StepVerifier.create(evaluator.evaluate(QUESTION, GOLD, TRACE))
                .assertNext(result -> {
                    assertThat(result.answerCostUsd()).isCloseTo(0.10014, within(1e-12));
                    assertThat(result.judgeCostUsd()).isCloseTo(0.00019, within(1e-12));
                })
                .verifyComplete();
    }

    @Test
    void missingAnswerPriceForPaidUsageFailsLoudly() {
        AnswerExecution execution = new AnswerExecution(
                answeredExecution().response(),
                List.of("chunk-1"),
                CONTEXT,
                "paid-model",
                10,
                5,
                1,
                0,
                List.of());
        when(answerService.askForEvaluation(QUESTION, TRACE))
                .thenReturn(Mono.just(execution));
        EvaluationAnswerPathEvaluator evaluator = evaluator(Map.of(), 0.10);

        StepVerifier.create(evaluator.evaluate(QUESTION, GOLD, TRACE))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("paid-model"))
                .verify();
        verifyNoInteractions(judgeClient);
    }

    @Test
    void judgeFailureSurfacesAsAnOperationalError() {
        when(answerService.askForEvaluation(QUESTION, TRACE))
                .thenReturn(Mono.just(answeredExecution()));
        when(judgeClient.judge(eq(QUESTION), eq(GOLD), eq(
                        "Reset links expire after 20 minutes [chunk-1]."), eq(CONTEXT)))
                .thenReturn(Mono.error(new EvaluationJudgeException("malformed judge output")));
        EvaluationAnswerPathEvaluator evaluator = evaluator(
                Map.of(
                        "answer-model", new ModelPrice(1.0, 2.0),
                        "judge-model", new ModelPrice(3.0, 4.0)),
                0.10);

        StepVerifier.create(evaluator.evaluate(QUESTION, GOLD, TRACE))
                .expectError(EvaluationJudgeException.class)
                .verify();
    }

    private EvaluationAnswerPathEvaluator evaluator(
            Map<String, ModelPrice> prices, double coherePerQuery) {
        return new EvaluationAnswerPathEvaluator(
                answerService, judgeClient, prices, coherePerQuery);
    }

    private static AnswerExecution answeredExecution() {
        Citation citation = new Citation(
                "chunk-1",
                "doc-1",
                "version-1",
                "test://chunk-1",
                List.of("Guide"),
                1,
                1,
                0.25,
                0.9);
        AskResponse response = new AskResponse(
                AnswerModels.ANSWERED,
                "Reset links expire after 20 minutes [chunk-1].",
                null,
                List.of(citation),
                List.of("rerank"),
                new ModelIds("embed", "rerank", "answer-model"),
                TRACE);
        return new AnswerExecution(
                response,
                List.of(
                        "chunk-1", "chunk-2", "chunk-3", "chunk-4", "chunk-5",
                        "chunk-6", "chunk-7", "chunk-8", "chunk-9", "chunk-10"),
                CONTEXT,
                "answer-model",
                100,
                20,
                2,
                1,
                List.of("rerank"));
    }
}