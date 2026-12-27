package io.github.isinghayush007.hybridrag.evaluation;

import java.util.List;

/**
 * Per-question evaluation result.
 *
 * <p>Retrieval and citation scores are nullable when the metric does not apply: retrieval scores
 * are {@code null} when the question has no gold chunk IDs, and citation accuracy is {@code null}
 * when no answer was produced (abstention or error). Latency, token counts, and cost are always
 * recorded so failed runs remain visible in the report.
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
        List<String> citedChunkIds,
        Double citationAccuracy,
        long latencyMs,
        String answerModel,
        long inputTokens,
        long outputTokens,
        double estimatedCostUsd,
        List<String> degraded,
        String error,
        boolean abstentionCorrect) {

    public QuestionEvaluation {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("category must not be blank");
        }
        if (outcome == null) {
            throw new IllegalArgumentException("outcome must not be null");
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
        requireUnitInterval(citationAccuracy, "citationAccuracy");
        retrievedChunkIds = retrievedChunkIds == null ? List.of() : List.copyOf(retrievedChunkIds);
        goldChunkIds = goldChunkIds == null ? List.of() : List.copyOf(goldChunkIds);
        citedChunkIds = citedChunkIds == null ? List.of() : List.copyOf(citedChunkIds);
        degraded = degraded == null ? List.of() : List.copyOf(degraded);
        abstentionCorrect = Metrics.abstentionCorrect(answerable, outcome);
    }

    /**
     * Convenience constructor that derives {@code abstentionCorrect} from the answerability label
     * and outcome. The canonical component always stores that derived value, so JSON round-trips
     * and reports cannot disagree with the metric formula.
     */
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
                citedChunkIds,
                citationAccuracy,
                latencyMs,
                answerModel,
                inputTokens,
                outputTokens,
                estimatedCostUsd,
                degraded,
                error,
                false);
    }

    private static void requireUnitInterval(Double value, String field) {
        if (value != null && (!Double.isFinite(value) || value < 0.0 || value > 1.0)) {
            throw new IllegalArgumentException(field + " must be between 0 and 1");
        }
    }

    /** The answer path outcome used to judge abstention behavior. */
    public enum AnswerOutcome {
        ANSWERED,
        ABSTAINED,
        ERROR
    }
}