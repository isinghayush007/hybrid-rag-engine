package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Map;

/**
 * Estimates model cost from caller-supplied per-model token prices.
 *
 * <p>Prices are looked up by exact model ID. An unknown model with non-zero token usage fails
 * loudly rather than silently reporting a misleading zero cost; configure a zero-priced entry
 * for free/local models. Calls with no token usage cost {@code 0.0} without requiring a price.
 */
public final class CostEstimator {

    private final Map<String, ModelPrice> prices;

    public CostEstimator(Map<String, ModelPrice> prices) {
        this.prices = prices == null ? Map.of() : Map.copyOf(prices);
    }

    public double estimate(String model, long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
        if (inputTokens == 0 && outputTokens == 0) {
            return 0.0;
        }
        ModelPrice price = model == null ? null : prices.get(model);
        if (price == null) {
            throw new IllegalArgumentException("No token price configured for model: " + model);
        }
        return price.costFor(inputTokens, outputTokens);
    }
}