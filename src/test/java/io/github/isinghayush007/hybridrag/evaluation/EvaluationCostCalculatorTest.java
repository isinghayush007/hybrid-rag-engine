package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.Map;
import org.junit.jupiter.api.Test;

class EvaluationCostCalculatorTest {

    @Test
    void combinesAnswerTokensAndPerQueryRerankCharge() {
        EvaluationCostCalculator calculator = new EvaluationCostCalculator(
                Map.of("answer-model", new ModelPrice(1.0, 2.0)), 0.25);

        assertThat(calculator.answerCost("answer-model", 1_000_000, 500_000, 2))
                .isCloseTo(2.5, within(1e-12));
        assertThat(calculator.answerCost("answer-model", 0, 0, 0)).isZero();
    }

    @Test
    void reportsJudgeCostSeparately() {
        EvaluationCostCalculator calculator = new EvaluationCostCalculator(
                Map.of(
                        "answer-model", new ModelPrice(1.0, 2.0),
                        "judge-model", new ModelPrice(3.0, 4.0)),
                0.25);

        assertThat(calculator.judgeCost("judge-model", 1_000_000, 1_000_000))
                .isCloseTo(7.0, within(1e-12));
    }

    @Test
    void missingPriceForPaidUsageFailsLoudly() {
        EvaluationCostCalculator calculator = new EvaluationCostCalculator(Map.of(), 0.25);

        assertThatThrownBy(() -> calculator.answerCost("paid-model", 10, 5, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paid-model");
        assertThatThrownBy(() -> calculator.judgeCost("paid-judge", 10, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paid-judge");
    }

    @Test
    void zeroUsageDoesNotRequireAPrice() {
        EvaluationCostCalculator calculator = new EvaluationCostCalculator(Map.of(), 0.25);

        assertThat(calculator.answerCost(null, 0, 0, 0)).isZero();
        assertThat(calculator.judgeCost(null, 0, 0)).isZero();
    }

    @Test
    void rejectsNegativeInputs() {
        assertThatThrownBy(() -> new EvaluationCostCalculator(Map.of(), -0.01))
                .isInstanceOf(IllegalArgumentException.class);
        EvaluationCostCalculator calculator = new EvaluationCostCalculator(Map.of(), 0.25);
        assertThatThrownBy(() -> calculator.answerCost("model", 0, 0, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}