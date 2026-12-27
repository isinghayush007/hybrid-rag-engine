package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Aggregate evaluation metrics.
 *
 * <p>Each scored count is the applicability denominator for the matching metric. Recall and nDCG
 * have separate counts because a row may carry only one of the two scores. ANN recall uses
 * questions with an exact baseline, citation/answer-quality metrics use questions where those
 * scores were produced, and abstention uses questions that reached an answer-stage outcome. When
 * a denominator is zero the matching metric is {@code null} (reported as N/A), never a
 * misleading {@code 0.0}. An empty result set therefore has zero counts and null metric values.
 */
public record AggregateMetrics(
        int questionCount,
        int answerableCount,
        int retrievalScoredCount,
        int ndcgScoredCount,
        int annRecallScoredCount,
        int citationScoredCount,
        int answerCorrectnessScoredCount,
        int faithfulnessScoredCount,
        int abstentionScoredCount,
        Double recallAt10,
        Double ndcgAt10,
        Double annRecallAt10,
        Double citationAccuracy,
        Double answerCorrectness,
        Double faithfulness,
        Double abstentionAccuracy,
        long p50LatencyMs,
        long p95LatencyMs,
        long inputTokens,
        long outputTokens,
        double estimatedCostUsd,
        int degradedQuestionCount) {
}