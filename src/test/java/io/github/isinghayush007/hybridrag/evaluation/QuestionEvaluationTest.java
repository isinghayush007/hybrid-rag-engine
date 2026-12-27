package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QuestionEvaluationTest {

    @Test
    void abstentionCorrectIsDerivedFromAnswerabilityAndOutcome() {
        assertThat(evaluation(true, AnswerOutcome.ANSWERED).abstentionCorrect()).isTrue();
        assertThat(evaluation(true, AnswerOutcome.ABSTAINED).abstentionCorrect()).isFalse();
        assertThat(evaluation(false, AnswerOutcome.ABSTAINED).abstentionCorrect()).isTrue();
        assertThat(evaluation(false, AnswerOutcome.ANSWERED).abstentionCorrect()).isFalse();
        assertThat(evaluation(false, AnswerOutcome.ERROR).abstentionCorrect()).isFalse();
    }

    @Test
    void retrievalOnlyOutcomeLeavesAbstentionCorrectNull() {
        QuestionEvaluation evaluation = new QuestionEvaluation(
                "q", "c", true, null, null, List.of(), List.of(), null, null,
                List.of(), null, List.of(), null, null, null,
                0, null, 0, 0, 0.0, List.of(), null);

        assertThat(evaluation.outcome()).isNull();
        assertThat(evaluation.abstentionCorrect()).isNull();
        assertThat(evaluation.answerCorrectness()).isNull();
        assertThat(evaluation.faithfulness()).isNull();
    }

    @Test
    void listsAreDefensivelyCopied() {
        List<String> retrieved = new ArrayList<>(List.of("c1"));
        List<String> gold = new ArrayList<>(List.of("g1"));
        List<String> exact = new ArrayList<>(List.of("e1"));
        List<String> cited = new ArrayList<>(List.of("c1"));
        List<String> degraded = new ArrayList<>(List.of("rerank"));
        QuestionEvaluation evaluation = new QuestionEvaluation(
                "q", "c", true, AnswerOutcome.ANSWERED, "answer", retrieved, gold,
                1.0, 1.0, exact, 1.0, cited, 1.0, 0.9, 0.8,
                10, "model", 1, 1, 0.0, degraded, null);

        retrieved.add("c2");
        gold.add("g2");
        exact.add("e2");
        cited.add("c2");
        degraded.add("timeout");

        assertThat(evaluation.retrievedChunkIds()).containsExactly("c1");
        assertThat(evaluation.goldChunkIds()).containsExactly("g1");
        assertThat(evaluation.exactChunkIds()).containsExactly("e1");
        assertThat(evaluation.citedChunkIds()).containsExactly("c1");
        assertThat(evaluation.degraded()).containsExactly("rerank");
        assertThatThrownBy(() -> evaluation.degraded().add("other"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsOutOfRangeMetricsAndNegativeCounters() {
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 1.5, 0.0, 0.0, 0, 0, 0, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 0.0, -0.1, 0.0, 0, 0, 0, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 0.0, 0.0, 2.0, 0, 0, 0, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fullScores(1.1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fullScores(null, -0.1, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fullScores(null, null, 2.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 0.0, 0.0, 0.0, -1, 0, 0, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 0.0, 0.0, 0.0, 0, -1, 0, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluation(true, AnswerOutcome.ANSWERED, 0.0, 0.0, 0.0, 0, 0, 0, -1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullScoresAreAllowedForNonApplicableMetrics() {
        QuestionEvaluation evaluation = new QuestionEvaluation(
                "q", "c", false, AnswerOutcome.ABSTAINED, null, List.of(), List.of(),
                null, null, List.of(), null, 0, null, 0, 0, 0.0, List.of(), null);

        assertThat(evaluation.recallAt10()).isNull();
        assertThat(evaluation.ndcgAt10()).isNull();
        assertThat(evaluation.annRecallAt10()).isNull();
        assertThat(evaluation.citationAccuracy()).isNull();
        assertThat(evaluation.answerCorrectness()).isNull();
        assertThat(evaluation.faithfulness()).isNull();
        assertThat(evaluation.abstentionCorrect()).isTrue();
    }

    private static QuestionEvaluation fullScores(
            Double annRecall, Double answerCorrectness, Double faithfulness) {
        return new QuestionEvaluation(
                "q", "c", true, AnswerOutcome.ANSWERED, "answer", List.of(), List.of(),
                null, null, List.of(), annRecall, List.of(), null,
                answerCorrectness, faithfulness, 1, "model", 0, 0, 0.0, List.of(), null);
    }

    private static QuestionEvaluation evaluation(
            boolean answerable, AnswerOutcome outcome) {
        return evaluation(answerable, outcome, 1.0, 1.0, 1.0, 10, 1, 1, 0.0);
    }

    private static QuestionEvaluation evaluation(
            boolean answerable,
            AnswerOutcome outcome,
            Double recall,
            Double ndcg,
            Double citation,
            long latencyMs,
            long inputTokens,
            long outputTokens,
            double cost) {
        return new QuestionEvaluation(
                "q", "c", answerable, outcome, null, List.of(), List.of(),
                recall, ndcg, List.of(), citation, latencyMs, "model",
                inputTokens, outputTokens, cost, List.of(), null);
    }
}