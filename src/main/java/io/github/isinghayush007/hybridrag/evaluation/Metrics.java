package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Evaluation metric formulas.
 *
 * <p>Retrieval metrics use the first {@code k} distinct chunk IDs in ranked order. Gold chunk IDs
 * are treated as a set, so duplicate gold IDs never inflate a score.
 *
 * <ul>
 *   <li><b>Recall@k</b> = |relevant retrieved in top k| / |gold chunk IDs|.
 *   <li><b>nDCG@k</b> = DCG@k / IDCG@k with binary relevance: DCG@k =
 *       sum(rel_i / log2(i + 1)) for 1-based ranks i = 1..k, and IDCG@k is the DCG of the ideal
 *       ranking with min(|gold|, k) relevant items first.
 *   <li><b>Citation accuracy</b> = |distinct cited chunks that are gold| / |distinct cited
 *       chunks|. It is a precision-style measure over the chunks an answer chose to cite.
 *   <li><b>Abstention correctness</b> = answerable question answered, or unanswerable question
 *       abstained. Errors are never correct.
 *   <li><b>Latency percentile</b> = nearest-rank: for p in [0,100], sort ascending and take the
 *       value at rank max(1, ceil(p / 100 * n)); p=0 is the minimum and p=100 the maximum.
 * </ul>
 *
 * <p>Edge behavior: recall, nDCG, and citation accuracy return {@code 0.0} when their denominator
 * is empty (no gold chunks or no citations). Percentiles of an empty set return {@code 0}. The
 * aggregate helpers omit per-question retrieval/citation scores that are {@code null}; if no
 * question is applicable the aggregate is {@code 0.0}. Abstention accuracy is averaged over all
 * questions, so an all-unanswerable golden set is still fully defined.
 */
public final class Metrics {

    public static final int DEFAULT_K = 10;

    private Metrics() {
    }

    public static double recallAt10(
            List<String> rankedChunkIds, Collection<String> goldChunkIds) {
        return recallAtK(rankedChunkIds, goldChunkIds, DEFAULT_K);
    }

    public static double recallAtK(
            List<String> rankedChunkIds, Collection<String> goldChunkIds, int k) {
        requirePositive(k);
        Set<String> gold = normalized(goldChunkIds);
        if (gold.isEmpty()) {
            return 0.0;
        }
        long relevantRetrieved = topUnique(rankedChunkIds, k).stream()
                .filter(gold::contains)
                .count();
        return (double) relevantRetrieved / gold.size();
    }

    public static double ndcgAt10(
            List<String> rankedChunkIds, Collection<String> goldChunkIds) {
        return ndcgAtK(rankedChunkIds, goldChunkIds, DEFAULT_K);
    }

    public static double ndcgAtK(
            List<String> rankedChunkIds, Collection<String> goldChunkIds, int k) {
        requirePositive(k);
        Set<String> gold = normalized(goldChunkIds);
        if (gold.isEmpty()) {
            return 0.0;
        }
        double dcg = 0.0;
        int rank = 0;
        for (String chunkId : topUnique(rankedChunkIds, k)) {
            rank++;
            if (gold.contains(chunkId)) {
                dcg += discount(rank);
            }
        }
        double idealDcg = 0.0;
        int idealRelevant = Math.min(gold.size(), k);
        for (int idealRank = 1; idealRank <= idealRelevant; idealRank++) {
            idealDcg += discount(idealRank);
        }
        return idealDcg == 0.0 ? 0.0 : dcg / idealDcg;
    }

    public static double citationAccuracy(
            Collection<String> citedChunkIds, Collection<String> goldChunkIds) {
        Set<String> cited = normalized(citedChunkIds);
        if (cited.isEmpty()) {
            return 0.0;
        }
        Set<String> gold = normalized(goldChunkIds);
        long supported = cited.stream().filter(gold::contains).count();
        return (double) supported / cited.size();
    }

    public static boolean abstentionCorrect(boolean answerable, AnswerOutcome outcome) {
        if (outcome == null) {
            return false;
        }
        return answerable ? outcome == AnswerOutcome.ANSWERED : outcome == AnswerOutcome.ABSTAINED;
    }

    /** Correct answer/abstain decisions divided by all questions; empty input gives 0.0. */
    public static double abstentionAccuracy(Collection<QuestionEvaluation> results) {
        if (results == null || results.isEmpty()) {
            return 0.0;
        }
        long correct = results.stream().filter(QuestionEvaluation::abstentionCorrect).count();
        return (double) correct / results.size();
    }

    public static long percentile(Collection<Long> values, int percentile) {
        if (percentile < 0 || percentile > 100) {
            throw new IllegalArgumentException("percentile must be between 0 and 100");
        }
        if (values == null || values.isEmpty()) {
            return 0L;
        }
        long[] sorted = values.stream().mapToLong(Long::longValue).sorted().toArray();
        if (percentile == 0) {
            return sorted[0];
        }
        int rank = (int) Math.ceil(percentile / 100.0 * sorted.length);
        return sorted[Math.max(0, rank - 1)];
    }

    /** Aggregates over all questions; retrieval and citation means skip non-applicable rows. */
    public static AggregateMetrics aggregate(Collection<QuestionEvaluation> results) {
        List<QuestionEvaluation> items = results == null ? List.of() : List.copyOf(results);
        int questionCount = items.size();
        int answerableCount = (int) items.stream().filter(QuestionEvaluation::answerable).count();
        List<Double> recalls = items.stream()
                .map(QuestionEvaluation::recallAt10)
                .filter(Objects::nonNull)
                .toList();
        List<Double> ndcgs = items.stream()
                .map(QuestionEvaluation::ndcgAt10)
                .filter(Objects::nonNull)
                .toList();
        List<Double> citationScores = items.stream()
                .map(QuestionEvaluation::citationAccuracy)
                .filter(Objects::nonNull)
                .toList();
        double abstentionAccuracy = abstentionAccuracy(items);
        long p50 = percentile(items.stream().map(QuestionEvaluation::latencyMs).toList(), 50);
        long p95 = percentile(items.stream().map(QuestionEvaluation::latencyMs).toList(), 95);
        long inputTokens = items.stream().mapToLong(QuestionEvaluation::inputTokens).sum();
        long outputTokens = items.stream().mapToLong(QuestionEvaluation::outputTokens).sum();
        double cost = items.stream().mapToDouble(QuestionEvaluation::estimatedCostUsd).sum();
        int degradedQuestions = (int) items.stream()
                .filter(result -> !result.degraded().isEmpty())
                .count();
        return new AggregateMetrics(
                questionCount,
                answerableCount,
                recalls.size(),
                citationScores.size(),
                mean(recalls),
                mean(ndcgs),
                mean(citationScores),
                abstentionAccuracy,
                p50,
                p95,
                inputTokens,
                outputTokens,
                cost,
                degradedQuestions);
    }

    /** Aggregates per category, returned as an immutable map ordered by category name. */
    public static Map<String, AggregateMetrics> aggregateByCategory(
            Collection<QuestionEvaluation> results) {
        if (results == null || results.isEmpty()) {
            return Map.of();
        }
        Map<String, List<QuestionEvaluation>> grouped = results.stream()
                .collect(Collectors.groupingBy(
                        QuestionEvaluation::category, TreeMap::new, Collectors.toList()));
        Map<String, AggregateMetrics> aggregates = new TreeMap<>();
        grouped.forEach((category, items) -> aggregates.put(category, aggregate(items)));
        return Collections.unmodifiableMap(aggregates);
    }

    private static double discount(int oneBasedRank) {
        return 1.0 / (Math.log(oneBasedRank + 1.0) / Math.log(2.0));
    }

    private static Set<String> normalized(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Set.of();
        }
        return new LinkedHashSet<>(ids);
    }

    private static Set<String> topUnique(List<String> rankedChunkIds, int k) {
        if (rankedChunkIds == null || rankedChunkIds.isEmpty()) {
            return Set.of();
        }
        return rankedChunkIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(k)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static double mean(List<Double> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    }

    private static void requirePositive(int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
    }
}