package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CostEstimatorTest {

    @Test
    void estimatesCostFromConfiguredInputAndOutputPrices() {
        CostEstimator estimator = new CostEstimator(Map.of(
                "model-a", new ModelPrice(1.0, 2.0)));

        assertThat(estimator.estimate("model-a", 1_000_000, 500_000))
                .isCloseTo(2.0, within(1e-12));
        assertThat(estimator.estimate("model-a", 1_000, 1_000))
                .isCloseTo(0.003, within(1e-12));
    }

    @Test
    void zeroTokenUsageCostsNothingWithoutAPrice() {
        CostEstimator estimator = new CostEstimator(Map.of());

        assertThat(estimator.estimate("unknown", 0, 0)).isZero();
        assertThat(estimator.estimate(null, 0, 0)).isZero();
    }

    @Test
    void zeroPricedModelIsSupported() {
        CostEstimator estimator = new CostEstimator(Map.of(
                "local-model", new ModelPrice(0.0, 0.0)));

        assertThat(estimator.estimate("local-model", 123, 456)).isZero();
    }

    @Test
    void unknownModelWithUsageFailsLoudly() {
        CostEstimator estimator = new CostEstimator(Map.of(
                "model-a", new ModelPrice(1.0, 2.0)));

        assertThatThrownBy(() -> estimator.estimate("model-b", 10, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("model-b");
        assertThatThrownBy(() -> estimator.estimate(null, 10, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null");
    }

    @Test
    void rejectsNegativeTokenCounts() {
        CostEstimator estimator = new CostEstimator(Map.of(
                "model-a", new ModelPrice(1.0, 2.0)));

        assertThatThrownBy(() -> estimator.estimate("model-a", -1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelPrice(1.0, 2.0).costFor(-1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidPrices() {
        assertThatThrownBy(() -> new ModelPrice(-0.01, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelPrice(1.0, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelPrice(Double.POSITIVE_INFINITY, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void priceMapIsDefensivelyCopied() {
        Map<String, ModelPrice> prices = new HashMap<>();
        prices.put("model-a", new ModelPrice(1.0, 2.0));
        CostEstimator estimator = new CostEstimator(prices);

        prices.put("model-b", new ModelPrice(3.0, 4.0));

        assertThatThrownBy(() -> estimator.estimate("model-b", 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}