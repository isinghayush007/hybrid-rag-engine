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
import java.util.function.Function;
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
 *   <li><b>ANN recall@k</b> = fraction of the exact-search top-k baseline IDs recovered in the
 *       approximate top-k ranking. Both sides are truncated/deduplicated to k, so it isolates
 *       ANN index quality from retrieval quality against the golden set.
 *   <li><b>Citation accuracy</b> = |distinct cited chunks that are gold| / |distinct cited
 *       chunks|. It is a precision-style measure over the chunks an answer chose to cite.
 *   <li><b>Abstention correctness</b> = answerable question answered, or unanswerable question
 *       abstained. Errors are never correct. A retrieval-only row has no answer-stage outcome,
 *       so its abstention correctness is {@code null} (not applicable).
 *   <li><b>Latency percentile</b> = nearest-rank: for p in [0,100], sort ascending and take the
 *       value at rank max(1, ceil(p / 100 * n)); p=0 is the minimum and p=100 the maximum.
 * </ul>
 *
 * <p>Edge behavior: recall, nDCG, ANN recall, and citation accuracy return {@code 0.0} from the
 * single-question helpers when their denominator is empty (no gold/exact-baseline chunks or no
 * citations). Percentiles of an empty set return {@code 0}. Aggregate metrics instead return
 * {@code null} when no question is applicable, so reports can render N/A rather than a misleading
 * zero; the matching scored count is the denominator. Recall and nDCG use independent scored
 * counts so a row carrying only one score cannot skew the other's denominator. Retrieval
 * denominators require non-empty gold/exact baseline IDs and citation denominators require an
 * {@code ANSWERED} outcome, so even
 * a caller-supplied zero for a no-gold or abstained row cannot create a misleading aggregate.
 * Answer-correctness and faithfulness are caller-supplied per-question scores in [0,1],
 * aggregated only where present.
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

    /**
     * Recall of an approximate top-k ranking against the exact-search top-k baseline: the
     * fraction of the exact top-k IDs that also appear in the approximate top-k. Both rankings
     * are truncated/deduplicated to k first, so a longer exact baseline cannot dilute the score.
     * Returns 0.0 when the exact baseline is empty.
     */
    public static double annRecallAt10(
            List<String> annChunkIds, Collection<String> exactChunkIds) {
        return annRecallAtK(annChunkIds, exactChunkIds, DEFAULT_K);
    }

    public static double annRecallAtK(
            List<String> annChunkIds, Collection<String> exactChunkIds, int k) {
        requirePositive(k);
        Set<String> exactTopK = topUnique(exactChunkIds, k);
        if (exactTopK.isEmpty()) {
            return 0.0;
        }
        long recovered = topUnique(annChunkIds, k).stream()
                .filter(exactTopK::contains)
                .count();
        return (double) recovered / exactTopK.size();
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

    /**
     * Correct answer/abstain decisions divided by questions with an answer-stage outcome.
     * Returns {@code null} when no question reached the answer stage.
     */
    public static Double abstentionAccuracy(Collection<QuestionEvaluation> results) {
        if (results == null || results.isEmpty()) {
            return null;
        }
        List<Boolean> scored = results.stream()
                .map(QuestionEvaluation::abstentionCorrect)
                .filter(Objects::nonNull)
                .toList();
        if (scored.isEmpty()) {
            return null;
        }
        long correct = scored.stream().filter(Boolean::booleanValue).count();
        return (double) correct / scored.size();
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

    /** Aggregates all questions; metrics with no applicable rows are {@code null}. */
    public static AggregateMetrics aggregate(Collection<QuestionEvaluation> results) {
        List<QuestionEvaluation> items = results == null ? List.of() : List.copyOf(results);
        int questionCount = items.size();
        int answerableCount = (int) items.stream().filter(QuestionEvaluation::answerable).count();
        List<Double> recalls = items.stream()
                .filter(result -> !result.goldChunkIds().isEmpty())
                .map(QuestionEvaluation::recallAt10)
                .filter(Objects::nonNull)
                .toList();
        List<Double> ndcgs = items.stream()
                .filter(result -> !result.goldChunkIds().isEmpty())
                .map(QuestionEvaluation::ndcgAt10)
                .filter(Objects::nonNull)
                .toList();
        List<Double> annRecalls = items.stream()
                .filter(result -> !result.exactChunkIds().isEmpty())
                .map(QuestionEvaluation::annRecallAt10)
                .filter(Objects::nonNull)
                .toList();
        List<Double> citationScores = items.stream()
                .filter(result -> result.outcome() == AnswerOutcome.ANSWERED)
                .map(QuestionEvaluation::citationAccuracy)
                .filter(Objects::nonNull)
                .toList();
        List<Double> answerCorrectnessScores = scores(items, QuestionEvaluation::answerCorrectness);
        List<Double> faithfulnessScores = scores(items, QuestionEvaluation::faithfulness);
        List<Boolean> abstentionScores = items.stream()
                .map(QuestionEvaluation::abstentionCorrect)
                .filter(Objects::nonNull)
                .toList();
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
                ndcgs.size(),
                annRecalls.size(),
                citationScores.size(),
                answerCorrectnessScores.size(),
                faithfulnessScores.size(),
                abstentionScores.size(),
                mean(recalls),
                mean(ndcgs),
                mean(annRecalls),
                mean(citationScores),
                mean(answerCorrectnessScores),
                mean(faithfulnessScores),
                abstentionAccuracy(items),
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

    private static Set<String> topUnique(Collection<String> rankedChunkIds, int k) {
        if (rankedChunkIds == null || rankedChunkIds.isEmpty()) {
            return Set.of();
        }
        return rankedChunkIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(k)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static List<Double> scores(
            List<QuestionEvaluation> items, Function<QuestionEvaluation, Double> accessor) {
        return items.stream().map(accessor).filter(Objects::nonNull).toList();
    }

    private static Double mean(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    }

    private static void requirePositive(int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
    }
}