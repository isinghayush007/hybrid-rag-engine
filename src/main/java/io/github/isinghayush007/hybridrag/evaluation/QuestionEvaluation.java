package io.github.isinghayush007.hybridrag.evaluation;

import java.util.List;

/**
 * Per-question evaluation result.
 *
 * <p>All answer-stage fields are nullable so a retrieval-only run can be represented honestly:
 * {@code outcome}, {@code answer}, citation/answer-quality scores, and {@code abstentionCorrect}
 * stay {@code null} when no answer stage ran. {@code exactChunkIds} holds the exact-search
 * baseline ranking for ANN recall, independent of the gold chunk IDs used for gold recall.
 *
 * <p>Retrieval and citation scores are also nullable when their metric does not apply:
 * retrieval scores are {@code null} when the question has no gold chunk IDs, and citation
 * accuracy is {@code null} when no answer was produced. Latency, token counts, and cost are
 * always recorded so failed runs remain visible in the report.
 */
public record QuestionEvaluation(
        String question,
        String category,
        boolean answerable,
        AnswerOutcome outcome,
        String answer,
        List<String> retrievedChunkIds,
        List<String> goldChunkIds,
        Double recallAt10,
        Double ndcgAt10,
        List<String> exactChunkIds,
        Double annRecallAt10,
        List<String> citedChunkIds,
        Double citationAccuracy,
        Double answerCorrectness,
        Double faithfulness,
        long latencyMs,
        String answerModel,
        long inputTokens,
        long outputTokens,
        double estimatedCostUsd,
        List<String> degraded,
        String error,
        Boolean abstentionCorrect) {

    public QuestionEvaluation {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("category must not be blank");
        }
        if (latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must not be negative");
        }
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
        if (!Double.isFinite(estimatedCostUsd) || estimatedCostUsd < 0) {
            throw new IllegalArgumentException("estimatedCostUsd must be finite and non-negative");
        }
        requireUnitInterval(recallAt10, "recallAt10");
        requireUnitInterval(ndcgAt10, "ndcgAt10");
        requireUnitInterval(annRecallAt10, "annRecallAt10");
        requireUnitInterval(citationAccuracy, "citationAccuracy");
        requireUnitInterval(answerCorrectness, "answerCorrectness");
        requireUnitInterval(faithfulness, "faithfulness");
        retrievedChunkIds = retrievedChunkIds == null ? List.of() : List.copyOf(retrievedChunkIds);
        goldChunkIds = goldChunkIds == null ? List.of() : List.copyOf(goldChunkIds);
        exactChunkIds = exactChunkIds == null ? List.of() : List.copyOf(exactChunkIds);
        citedChunkIds = citedChunkIds == null ? List.of() : List.copyOf(citedChunkIds);
        degraded = degraded == null ? List.of() : List.copyOf(degraded);
        abstentionCorrect = outcome == null ? null : Metrics.abstentionCorrect(answerable, outcome);
    }

    /** Full constructor; {@code abstentionCorrect} is derived from answerability and outcome. */
    public QuestionEvaluation(
            String question,
            String category,
            boolean answerable,
            AnswerOutcome outcome,
            String answer,
            List<String> retrievedChunkIds,
            List<String> goldChunkIds,
            Double recallAt10,
            Double ndcgAt10,
            List<String> exactChunkIds,
            Double annRecallAt10,
            List<String> citedChunkIds,
            Double citationAccuracy,
            Double answerCorrectness,
            Double faithfulness,
            long latencyMs,
            String answerModel,
            long inputTokens,
            long outputTokens,
            double estimatedCostUsd,
            List<String> degraded,
            String error) {
        this(
                question,
                category,
                answerable,
                outcome,
                answer,
                retrievedChunkIds,
                goldChunkIds,
                recallAt10,
                ndcgAt10,
                exactChunkIds,
                annRecallAt10,
                citedChunkIds,
                citationAccuracy,
                answerCorrectness,
                faithfulness,
                latencyMs,
                answerModel,
                inputTokens,
                outputTokens,
                estimatedCostUsd,
                degraded,
                error,
                null);
    }

    /** Convenience constructor for runs without answer-quality or exact-baseline scoring. */
    public QuestionEvaluation(
            String question,
            String category,
            boolean answerable,
            AnswerOutcome outcome,
            String answer,
            List<String> retrievedChunkIds,
            List<String> goldChunkIds,
            Double recallAt10,
            Double ndcgAt10,
            List<String> citedChunkIds,
            Double citationAccuracy,
            long latencyMs,
            String answerModel,
            long inputTokens,
            long outputTokens,
            double estimatedCostUsd,
            List<String> degraded,
            String error) {
        this(
                question,
                category,
                answerable,
                outcome,
                answer,
                retrievedChunkIds,
                goldChunkIds,
                recallAt10,
                ndcgAt10,
                List.of(),
                null,
                citedChunkIds,
                citationAccuracy,
                null,
                null,
                latencyMs,
                answerModel,
                inputTokens,
                outputTokens,
                estimatedCostUsd,
                degraded,
                error,
                null);
    }

    private static void requireUnitInterval(Double value, String field) {
        if (value != null && (!Double.isFinite(value) || value < 0.0 || value > 1.0)) {
            throw new IllegalArgumentException(field + " must be between 0 and 1");
        }
    }

    /** The answer path outcome, or {@code null} when the run stopped after retrieval. */
    public enum AnswerOutcome {
        ANSWERED,
        ABSTAINED,
        ERROR
    }
}