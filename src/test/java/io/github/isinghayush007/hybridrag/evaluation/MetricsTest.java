package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MetricsTest {

    @Test
    void recallAtKCountsDistinctRelevantChunksInTheTopK() {
        assertThat(Metrics.recallAtK(List.of("x", "a", "b"), List.of("a", "b"), 10))
                .isEqualTo(1.0);
        assertThat(Metrics.recallAtK(List.of("a", "x"), List.of("a", "b"), 10))
                .isEqualTo(0.5);
        assertThat(Metrics.recallAtK(List.of("a", "a", "b"), List.of("a", "b"), 10))
                .isEqualTo(1.0);
    }

    @Test
    void recallAtKRespectsTheRankCutoff() {
        List<String> ranked = IntStream.rangeClosed(1, 11)
                .mapToObj(rank -> "c" + rank)
                .toList();

        assertThat(Metrics.recallAtK(ranked, List.of("c11"), 10)).isEqualTo(0.0);
        assertThat(Metrics.recallAtK(ranked, List.of("c11"), 11)).isEqualTo(1.0);
    }

    @Test
    void at10ConvenienceMethodsUseTenResults() {
        List<String> ranked = IntStream.rangeClosed(1, 11)
                .mapToObj(rank -> "c" + rank)
                .toList();

        assertThat(Metrics.recallAt10(ranked, List.of("c11"))).isZero();
        assertThat(Metrics.ndcgAt10(ranked, List.of("c11"))).isZero();
        assertThat(Metrics.recallAt10(List.of("c11"), List.of("c11"))).isEqualTo(1.0);
        assertThat(Metrics.ndcgAt10(List.of("c11"), List.of("c11")))
                .isCloseTo(1.0, within(1e-12));
    }

    @Test
    void annRecallUsesExactBaselineInsteadOfGoldChunks() {
        List<String> annRanking = List.of("a", "b");
        List<String> exactBaseline = List.of("a", "c");
        List<String> gold = List.of("b");

        assertThat(Metrics.annRecallAt10(annRanking, exactBaseline)).isEqualTo(0.5);
        assertThat(Metrics.recallAt10(annRanking, gold)).isEqualTo(1.0);
    }

    @Test
    void annRecallAtKTruncatesExactBaselineToTopK() {
        List<String> exactBaseline = IntStream.rangeClosed(1, 20)
                .mapToObj(rank -> "c" + rank)
                .toList();
        List<String> perfectAnn = IntStream.rangeClosed(1, 10)
                .mapToObj(rank -> "c" + rank)
                .toList();
        List<String> partialAnn = List.of("c1", "c2", "c3", "c4", "c5", "x6", "x7", "x8", "x9", "x10");

        assertThat(Metrics.annRecallAtK(perfectAnn, exactBaseline, 10))
                .isCloseTo(1.0, within(1e-12));
        assertThat(Metrics.annRecallAt10(perfectAnn, exactBaseline))
                .isCloseTo(1.0, within(1e-12));
        assertThat(Metrics.annRecallAtK(partialAnn, exactBaseline, 10))
                .isCloseTo(0.5, within(1e-12));
    }

    @Test
    void recallAtKWithNoGoldChunksIsZero() {
        assertThat(Metrics.recallAtK(List.of("a"), List.of(), 10)).isEqualTo(0.0);
        assertThat(Metrics.recallAtK(List.of("a"), null, 10)).isEqualTo(0.0);
    }

    @Test
    void ndcgAtKUsesBinaryGainAndLog2Discount() {
        double idealTwo = 1.0 + 1.0 / (Math.log(3.0) / Math.log(2.0));

        assertThat(Metrics.ndcgAtK(List.of("a", "b"), List.of("a", "b"), 10))
                .isCloseTo(1.0, within(1e-12));
        assertThat(Metrics.ndcgAtK(List.of("b", "a"), List.of("a", "b"), 10))
                .isCloseTo(1.0, within(1e-12));
        assertThat(Metrics.ndcgAtK(List.of("a", "x"), List.of("a", "b"), 10))
                .isCloseTo(1.0 / idealTwo, within(1e-12));
        assertThat(Metrics.ndcgAtK(List.of("x", "a"), List.of("a", "b"), 10))
                .isCloseTo((1.0 / (Math.log(3.0) / Math.log(2.0))) / idealTwo, within(1e-12));
    }

    @Test
    void ndcgAtKDeduplicatesRetrievedChunksAndHandlesEmptyGold() {
        assertThat(Metrics.ndcgAtK(List.of("a", "a", "a"), List.of("a"), 10))
                .isCloseTo(1.0, within(1e-12));
        assertThat(Metrics.ndcgAtK(List.of("a"), List.of(), 10)).isEqualTo(0.0);
    }

    @Test
    void ndcgAtKIdealRankingIsCappedAtK() {
        List<String> ranked = IntStream.rangeClosed(1, 5)
                .mapToObj(rank -> "c" + rank)
                .toList();
        List<String> gold = List.of("c1", "c2", "c3", "c4", "c5");

        assertThat(Metrics.ndcgAtK(ranked, gold, 3)).isCloseTo(1.0, within(1e-12));
    }

    @Test
    void citationAccuracyIsPrecisionOverDistinctCitedChunks() {
        assertThat(Metrics.citationAccuracy(List.of("a", "b"), List.of("a", "c")))
                .isEqualTo(0.5);
        assertThat(Metrics.citationAccuracy(List.of("a", "a", "b"), List.of("a")))
                .isEqualTo(0.5);
        assertThat(Metrics.citationAccuracy(List.of("a", "b"), List.of("a", "b")))
                .isEqualTo(1.0);
    }

    @Test
    void citationAccuracyWithNoCitationsOrNoGoldIsZero() {
        assertThat(Metrics.citationAccuracy(List.of(), List.of("a"))).isEqualTo(0.0);
        assertThat(Metrics.citationAccuracy(List.of("a"), List.of())).isEqualTo(0.0);
    }

    @Test
    void abstentionCorrectMatchesAnswerabilityToOutcome() {
        assertThat(Metrics.abstentionCorrect(true, AnswerOutcome.ANSWERED)).isTrue();
        assertThat(Metrics.abstentionCorrect(true, AnswerOutcome.ABSTAINED)).isFalse();
        assertThat(Metrics.abstentionCorrect(false, AnswerOutcome.ABSTAINED)).isTrue();
        assertThat(Metrics.abstentionCorrect(false, AnswerOutcome.ANSWERED)).isFalse();
        assertThat(Metrics.abstentionCorrect(false, AnswerOutcome.ERROR)).isFalse();
        assertThat(Metrics.abstentionCorrect(true, null)).isFalse();
    }

    @Test
    void abstentionAccuracySkipsRetrievalOnlyRows() {
        List<QuestionEvaluation> results = List.of(
                result("c", true, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of(), null, 1, 0, 0, 0.0, List.of()),
                result("c", false, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of(), null, 1, 0, 0, 0.0, List.of()),
                result("c", true, null, List.of("g1"),
                        1.0, 1.0, List.of(), null, 1, 0, 0, 0.0, List.of()));

        assertThat(Metrics.abstentionAccuracy(results)).isEqualTo(0.5);
        assertThat(Metrics.abstentionAccuracy(List.of())).isNull();
        assertThat(Metrics.abstentionAccuracy(null)).isNull();
    }

    @Test
    void percentileUsesNearestRank() {
        List<Long> oneToHundred = IntStream.rangeClosed(1, 100)
                .mapToObj(Long::valueOf)
                .toList();

        assertThat(Metrics.percentile(oneToHundred, 50)).isEqualTo(50L);
        assertThat(Metrics.percentile(oneToHundred, 95)).isEqualTo(95L);
        assertThat(Metrics.percentile(oneToHundred, 0)).isEqualTo(1L);
        assertThat(Metrics.percentile(oneToHundred, 100)).isEqualTo(100L);
        assertThat(Metrics.percentile(List.of(40L, 10L, 30L, 20L), 50)).isEqualTo(20L);
        assertThat(Metrics.percentile(List.of(40L, 10L, 30L, 20L), 95)).isEqualTo(40L);
        assertThat(Metrics.percentile(List.of(7L), 95)).isEqualTo(7L);
    }

    @Test
    void percentileOfEmptySetIsZeroAndInvalidPercentileFails() {
        assertThat(Metrics.percentile(List.of(), 95)).isZero();
        assertThatThrownBy(() -> Metrics.percentile(List.of(1L), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Metrics.percentile(List.of(1L), 101))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aggregateSkipsNonApplicableRetrievalAndCitationScores() {
        List<QuestionEvaluation> results = List.of(
                result("factoid", true, AnswerOutcome.ANSWERED, List.of("g1"),
                        1.0, 1.0, List.of("g1"), 1.0, 100, 1000, 500, 0.01, List.of()),
                result("factoid", false, AnswerOutcome.ABSTAINED, List.of(),
                        null, null, List.of(), null, 200, 0, 0, 0.0, List.of("rerank")),
                result("multi-hop", true, AnswerOutcome.ABSTAINED, List.of("g2"),
                        0.0, 0.0, List.of(), null, 300, 0, 0, 0.02, List.of()),
                result("multi-hop", false, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of("x"), 0.0, 400, 0, 0, 0.03,
                        List.of("rerank", "timeout")));

        AggregateMetrics metrics = Metrics.aggregate(results);

        assertThat(metrics.questionCount()).isEqualTo(4);
        assertThat(metrics.answerableCount()).isEqualTo(2);
        assertThat(metrics.retrievalScoredCount()).isEqualTo(2);
        assertThat(metrics.ndcgScoredCount()).isEqualTo(2);
        assertThat(metrics.citationScoredCount()).isEqualTo(2);
        assertThat(metrics.abstentionScoredCount()).isEqualTo(4);
        assertThat(metrics.recallAt10()).isCloseTo(0.5, within(1e-12));
        assertThat(metrics.ndcgAt10()).isCloseTo(0.5, within(1e-12));
        assertThat(metrics.citationAccuracy()).isCloseTo(0.5, within(1e-12));
        assertThat(metrics.abstentionAccuracy()).isCloseTo(0.5, within(1e-12));
        assertThat(metrics.annRecallAt10()).isNull();
        assertThat(metrics.answerCorrectness()).isNull();
        assertThat(metrics.faithfulness()).isNull();
        assertThat(metrics.p50LatencyMs()).isEqualTo(200L);
        assertThat(metrics.p95LatencyMs()).isEqualTo(400L);
        assertThat(metrics.inputTokens()).isEqualTo(1000L);
        assertThat(metrics.outputTokens()).isEqualTo(500L);
        assertThat(metrics.estimatedCostUsd()).isCloseTo(0.06, within(1e-12));
        assertThat(metrics.degradedQuestionCount()).isEqualTo(2);
    }

    @Test
    void aggregateRecallAndNdcgUseIndependentApplicabilityCounts() {
        QuestionEvaluation recallOnly = new QuestionEvaluation(
                "question", "c", true, AnswerOutcome.ANSWERED, "answer",
                List.of("g1"), List.of("g1"), 1.0, null,
                List.of(), null, List.of("g1"), 1.0, null, null,
                10, "model", 0, 0, 0.0, List.of(), null);
        QuestionEvaluation ndcgOnly = new QuestionEvaluation(
                "question", "c", true, AnswerOutcome.ANSWERED, "answer",
                List.of("g2"), List.of("g2"), null, 0.5,
                List.of(), null, List.of("g2"), 1.0, null, null,
                10, "model", 0, 0, 0.0, List.of(), null);

        AggregateMetrics metrics = Metrics.aggregate(List.of(recallOnly, ndcgOnly));

        assertThat(metrics.retrievalScoredCount()).isEqualTo(1);
        assertThat(metrics.ndcgScoredCount()).isEqualTo(1);
        assertThat(metrics.recallAt10()).isEqualTo(1.0);
        assertThat(metrics.ndcgAt10()).isEqualTo(0.5);
    }

    @Test
    void aggregateKeepsAnnRecallAndAnswerQualitySeparateFromGoldAndCitation() {
        QuestionEvaluation evaluated = new QuestionEvaluation(
                "question", "c", true, AnswerOutcome.ANSWERED, "answer",
                List.of("g1"), List.of("g1"), 0.5, 0.5,
                List.of("e1"), 1.0,
                List.of("g1"), 1.0, 0.8, 0.9,
                10, "model", 0, 0, 0.01, List.of(), null);
        QuestionEvaluation retrievalOnly = new QuestionEvaluation(
                "question", "c", false, null, null,
                List.of("x"), List.of(), null, null,
                List.of(), null, List.of(), null, null, null,
                20, null, 0, 0, 0.0, List.of(), null);

        AggregateMetrics metrics = Metrics.aggregate(List.of(evaluated, retrievalOnly));

        assertThat(evaluated.goldChunkIds()).containsExactly("g1");
        assertThat(evaluated.exactChunkIds()).containsExactly("e1");
        assertThat(metrics.retrievalScoredCount()).isEqualTo(1);
        assertThat(metrics.recallAt10()).isEqualTo(0.5);
        assertThat(metrics.annRecallScoredCount()).isEqualTo(1);
        assertThat(metrics.annRecallAt10()).isEqualTo(1.0);
        assertThat(metrics.citationScoredCount()).isEqualTo(1);
        assertThat(metrics.answerCorrectnessScoredCount()).isEqualTo(1);
        assertThat(metrics.answerCorrectness()).isEqualTo(0.8);
        assertThat(metrics.faithfulnessScoredCount()).isEqualTo(1);
        assertThat(metrics.faithfulness()).isEqualTo(0.9);
        assertThat(metrics.abstentionScoredCount()).isEqualTo(1);
        assertThat(metrics.abstentionAccuracy()).isEqualTo(1.0);
    }

    @Test
    void aggregateRetrievalOnlyRowsHaveNullAnswerMetrics() {
        QuestionEvaluation retrievalOnly = new QuestionEvaluation(
                "question", "c", true, null, null,
                List.of("g1"), List.of("g1"), 1.0, 1.0,
                List.of(), null, List.of(), null, null, null,
                10, null, 0, 0, 0.0, List.of(), null);

        AggregateMetrics metrics = Metrics.aggregate(List.of(retrievalOnly));

        assertThat(retrievalOnly.outcome()).isNull();
        assertThat(retrievalOnly.abstentionCorrect()).isNull();
        assertThat(metrics.questionCount()).isEqualTo(1);
        assertThat(metrics.answerableCount()).isEqualTo(1);
        assertThat(metrics.retrievalScoredCount()).isEqualTo(1);
        assertThat(metrics.recallAt10()).isEqualTo(1.0);
        assertThat(metrics.ndcgAt10()).isEqualTo(1.0);
        assertThat(metrics.annRecallScoredCount()).isZero();
        assertThat(metrics.annRecallAt10()).isNull();
        assertThat(metrics.citationScoredCount()).isZero();
        assertThat(metrics.citationAccuracy()).isNull();
        assertThat(metrics.answerCorrectnessScoredCount()).isZero();
        assertThat(metrics.answerCorrectness()).isNull();
        assertThat(metrics.faithfulnessScoredCount()).isZero();
        assertThat(metrics.faithfulness()).isNull();
        assertThat(metrics.abstentionScoredCount()).isZero();
        assertThat(metrics.abstentionAccuracy()).isNull();
    }

    @Test
    void aggregateIgnoresZeroScoresOnNonApplicableRows() {
        QuestionEvaluation noGoldAbstained = new QuestionEvaluation(
                "question", "c", false, AnswerOutcome.ABSTAINED, null,
                List.of("x"), List.of(), 0.0, 0.0,
                List.of(), 0.0,
                List.of(), 0.0, null, null,
                10, "model", 0, 0, 0.0, List.of(), null);
        QuestionEvaluation retrievalOnly = new QuestionEvaluation(
                "question", "c", true, null, null,
                List.of("x"), List.of("g1"), null, null,
                List.of("e1"), null,
                List.of("x"), 0.0, null, null,
                10, null, 0, 0, 0.0, List.of(), null);

        AggregateMetrics metrics = Metrics.aggregate(List.of(noGoldAbstained, retrievalOnly));

        assertThat(metrics.retrievalScoredCount()).isZero();
        assertThat(metrics.recallAt10()).isNull();
        assertThat(metrics.ndcgAt10()).isNull();
        assertThat(metrics.annRecallScoredCount()).isZero();
        assertThat(metrics.annRecallAt10()).isNull();
        assertThat(metrics.citationScoredCount()).isZero();
        assertThat(metrics.citationAccuracy()).isNull();
        assertThat(metrics.abstentionScoredCount()).isEqualTo(1);
        assertThat(metrics.abstentionAccuracy()).isEqualTo(1.0);
    }

    @Test
    void aggregateByCategorySplitsMetricsAndSortsKeys() {
        List<QuestionEvaluation> results = List.of(
                result("multi-hop", true, AnswerOutcome.ABSTAINED, List.of("g2"),
                        0.0, 0.0, List.of(), null, 300, 0, 0, 0.02, List.of()),
                result("factoid", true, AnswerOutcome.ANSWERED, List.of("g1"),
                        1.0, 1.0, List.of("g1"), 1.0, 100, 0, 0, 0.01, List.of()),
                result("multi-hop", false, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of("x"), 0.0, 400, 0, 0, 0.03, List.of("timeout")),
                result("factoid", false, AnswerOutcome.ABSTAINED, List.of(),
                        null, null, List.of(), null, 200, 0, 0, 0.0, List.of("rerank")));

        Map<String, AggregateMetrics> byCategory = Metrics.aggregateByCategory(results);

        assertThat(byCategory.keySet()).containsExactly("factoid", "multi-hop");
        AggregateMetrics factoid = byCategory.get("factoid");
        assertThat(factoid.questionCount()).isEqualTo(2);
        assertThat(factoid.answerableCount()).isEqualTo(1);
        assertThat(factoid.recallAt10()).isEqualTo(1.0);
        assertThat(factoid.citationAccuracy()).isEqualTo(1.0);
        assertThat(factoid.abstentionAccuracy()).isEqualTo(1.0);
        assertThat(factoid.p50LatencyMs()).isEqualTo(100L);
        assertThat(factoid.p95LatencyMs()).isEqualTo(200L);
        assertThat(factoid.degradedQuestionCount()).isEqualTo(1);

        AggregateMetrics multiHop = byCategory.get("multi-hop");
        assertThat(multiHop.questionCount()).isEqualTo(2);
        assertThat(multiHop.answerableCount()).isEqualTo(1);
        assertThat(multiHop.recallAt10()).isEqualTo(0.0);
        assertThat(multiHop.citationAccuracy()).isEqualTo(0.0);
        assertThat(multiHop.abstentionAccuracy()).isEqualTo(0.0);
        assertThat(multiHop.p50LatencyMs()).isEqualTo(300L);
        assertThat(multiHop.p95LatencyMs()).isEqualTo(400L);
        assertThat(multiHop.degradedQuestionCount()).isEqualTo(1);
    }

    @Test
    void emptyAggregateHasNullMetricsAndZeroCounts() {
        AggregateMetrics metrics = Metrics.aggregate(List.of());

        assertThat(metrics.questionCount()).isZero();
        assertThat(metrics.answerableCount()).isZero();
        assertThat(metrics.retrievalScoredCount()).isZero();
        assertThat(metrics.ndcgScoredCount()).isZero();
        assertThat(metrics.annRecallScoredCount()).isZero();
        assertThat(metrics.citationScoredCount()).isZero();
        assertThat(metrics.answerCorrectnessScoredCount()).isZero();
        assertThat(metrics.faithfulnessScoredCount()).isZero();
        assertThat(metrics.abstentionScoredCount()).isZero();
        assertThat(metrics.recallAt10()).isNull();
        assertThat(metrics.ndcgAt10()).isNull();
        assertThat(metrics.annRecallAt10()).isNull();
        assertThat(metrics.citationAccuracy()).isNull();
        assertThat(metrics.answerCorrectness()).isNull();
        assertThat(metrics.faithfulness()).isNull();
        assertThat(metrics.abstentionAccuracy()).isNull();
        assertThat(metrics.p50LatencyMs()).isZero();
        assertThat(metrics.p95LatencyMs()).isZero();
        assertThat(metrics.inputTokens()).isZero();
        assertThat(metrics.outputTokens()).isZero();
        assertThat(metrics.estimatedCostUsd()).isZero();
        assertThat(metrics.degradedQuestionCount()).isZero();
        assertThat(Metrics.aggregateByCategory(List.of())).isEmpty();
    }

    @Test
    void aggregateWithNoAnswerableQuestionsStillDefinesAbstentionAccuracy() {
        List<QuestionEvaluation> results = List.of(
                result("unanswerable", false, AnswerOutcome.ABSTAINED, List.of(),
                        null, null, List.of(), null, 10, 0, 0, 0.0, List.of()),
                result("unanswerable", false, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of("x"), 0.0, 20, 0, 0, 0.0, List.of()));

        AggregateMetrics metrics = Metrics.aggregate(results);

        assertThat(metrics.answerableCount()).isZero();
        assertThat(metrics.retrievalScoredCount()).isZero();
        assertThat(metrics.recallAt10()).isNull();
        assertThat(metrics.abstentionAccuracy()).isEqualTo(0.5);
    }

    @Test
    void categoryMapIsImmutable() {
        Map<String, AggregateMetrics> byCategory = Metrics.aggregateByCategory(List.of(
                result("factoid", true, AnswerOutcome.ANSWERED, List.of(),
                        null, null, List.of(), null, 1, 0, 0, 0.0, List.of())));

        assertThatThrownBy(() -> byCategory.put("other", byCategory.get("factoid")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    private static QuestionEvaluation result(
            String category,
            boolean answerable,
            AnswerOutcome outcome,
            List<String> gold,
            Double recall,
            Double ndcg,
            List<String> cited,
            Double citationAccuracy,
            long latencyMs,
            long inputTokens,
            long outputTokens,
            double cost,
            List<String> degraded) {
        return new QuestionEvaluation(
                "question",
                category,
                answerable,
                outcome,
                null,
                List.of(),
                gold,
                recall,
                ndcg,
                cited,
                citationAccuracy,
                latencyMs,
                "model",
                inputTokens,
                outputTokens,
                cost,
                degraded,
                null);
    }
}