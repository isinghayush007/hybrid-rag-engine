package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Answer-path and judge cost from caller-supplied token prices plus a configurable Cohere
 * per-query charge. A paid model with token usage but no configured price fails loudly through
 * {@link CostEstimator}; judge cost is calculated separately from answer cost.
 */
@Component
public final class EvaluationCostCalculator {

    private final CostEstimator costEstimator;
    private final double cohereUsdPerQuery;

    @Autowired
    public EvaluationCostCalculator(EvaluationProperties properties) {
        this(properties.modelPrices(), properties.cohereUsdPerQuery());
    }

    public EvaluationCostCalculator(
            Map<String, ModelPrice> modelPrices, double cohereUsdPerQuery) {
        if (!Double.isFinite(cohereUsdPerQuery) || cohereUsdPerQuery < 0) {
            throw new IllegalArgumentException(
                    "cohereUsdPerQuery must be finite and non-negative");
        }
        this.costEstimator = new CostEstimator(modelPrices);
        this.cohereUsdPerQuery = cohereUsdPerQuery;
    }

    /** Answer generation tokens plus one Cohere charge per rerank query attempted. */
    public double answerCost(
            String answerModel, long inputTokens, long outputTokens, int rerankCalls) {
        if (rerankCalls < 0) {
            throw new IllegalArgumentException("rerankCalls must not be negative");
        }
        return costEstimator.estimate(answerModel, inputTokens, outputTokens)
                + rerankCalls * cohereUsdPerQuery;
    }

    /** Judge tokens only; reported separately from the answer path. */
    public double judgeCost(String judgeModel, long inputTokens, long outputTokens) {
        return costEstimator.estimate(judgeModel, inputTokens, outputTokens);
    }
}