package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Aggregate evaluation metrics.
 *
 * <p>{@code retrievalScoredCount} counts questions with at least one gold chunk ID; recall and
 * nDCG are averaged over exactly those questions. {@code citationScoredCount} counts questions
 * with a non-null citation accuracy (normally questions that produced an answer). Abstention
 * accuracy is averaged over all questions. Empty applicable sets produce {@code 0.0}, and an
 * empty result set produces zero-valued metrics.
 */
public record AggregateMetrics(
        int questionCount,
        int answerableCount,
        int retrievalScoredCount,
        int citationScoredCount,
        double recallAt10,
        double ndcgAt10,
        double citationAccuracy,
        double abstentionAccuracy,
        long p50LatencyMs,
        long p95LatencyMs,
        long inputTokens,
        long outputTokens,
        double estimatedCostUsd,
        int degradedQuestionCount) {
}