package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.answer.AnswerExecution;
import io.github.isinghayush007.hybridrag.answer.AnswerModels;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.Citation;
import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.util.List;

/**
 * One golden-question answer-path evaluation. Answer latency and cost are kept separate from
 * offline judge latency and cost so evaluation overhead does not distort serving metrics.
 */
public record AnswerPathEvaluation(
        AnswerExecution execution,
        JudgeAssessment judge,
        long latencyMs,
        long judgeLatencyMs,
        double answerCostUsd,
        double judgeCostUsd) {

    public AnswerPathEvaluation {
        if (execution == null) {
            throw new IllegalArgumentException("execution must not be null");
        }
        if (latencyMs < 0 || judgeLatencyMs < 0) {
            throw new IllegalArgumentException("latency must not be negative");
        }
        if (!Double.isFinite(answerCostUsd) || answerCostUsd < 0
                || !Double.isFinite(judgeCostUsd) || judgeCostUsd < 0) {
            throw new IllegalArgumentException("cost must be finite and non-negative");
        }
    }

    public Double answerCorrectness() {
        return judge == null ? null : judge.correctness();
    }

    public Double faithfulness() {
        return judge == null ? null : judge.faithfulness();
    }

    public List<String> citedChunkIds() {
        return execution.response().citations().stream().map(Citation::chunkId).toList();
    }

    public String judgePromptSha256() {
        return judge == null ? null : judge.promptSha256();
    }

    /** Builds the evaluation-core row, computing retrieval metrics from the depth-10 ranking. */
    public QuestionEvaluation toQuestionEvaluation(GoldenExample example) {
        return toQuestionEvaluation(example, List.of(), null);
    }

    /**
     * Builds the evaluation-core row. {@code exactChunkIds}/{@code annRecallAt10} are supplied by
     * the retrieval runner when an exact baseline was measured for the same question.
     */
    public QuestionEvaluation toQuestionEvaluation(
            GoldenExample example, List<String> exactChunkIds, Double annRecallAt10) {
        if (example == null) {
            throw new IllegalArgumentException("example must not be null");
        }
        AskResponse response = execution.response();
        AnswerOutcome outcome = outcome(response.status());
        List<String> goldChunkIds = example.goldChunkIds();
        List<String> citedChunkIds = citedChunkIds();
        Double recallAt10 = goldChunkIds.isEmpty()
                ? null
                : Metrics.recallAt10(execution.retrievedChunkIds(), goldChunkIds);
        Double ndcgAt10 = goldChunkIds.isEmpty()
                ? null
                : Metrics.ndcgAt10(execution.retrievedChunkIds(), goldChunkIds);
        Double citationAccuracy = outcome == AnswerOutcome.ANSWERED
                ? Metrics.citationAccuracy(citedChunkIds, goldChunkIds)
                : null;
        return new QuestionEvaluation(
                example.question(),
                example.category(),
                example.answerable(),
                outcome,
                response.answer(),
                execution.retrievedChunkIds(),
                goldChunkIds,
                recallAt10,
                ndcgAt10,
                exactChunkIds == null ? List.of() : exactChunkIds,
                annRecallAt10,
                citedChunkIds,
                citationAccuracy,
                answerCorrectness(),
                faithfulness(),
                latencyMs,
                execution.answerModel(),
                execution.inputTokens(),
                execution.outputTokens(),
                answerCostUsd,
                execution.degraded(),
                null);
    }

    private static AnswerOutcome outcome(String status) {
        if (AnswerModels.ANSWERED.equals(status)) {
            return AnswerOutcome.ANSWERED;
        }
        if (AnswerModels.ABSTAINED.equals(status)) {
            return AnswerOutcome.ABSTAINED;
        }
        return AnswerOutcome.ERROR;
    }
}