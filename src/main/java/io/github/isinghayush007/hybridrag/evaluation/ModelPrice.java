package io.github.isinghayush007.hybridrag.evaluation;

/** Configurable token prices in USD per one million tokens. No provider defaults are baked in. */
public record ModelPrice(double inputUsdPerMillionTokens, double outputUsdPerMillionTokens) {

    public ModelPrice {
        if (!Double.isFinite(inputUsdPerMillionTokens) || inputUsdPerMillionTokens < 0) {
            throw new IllegalArgumentException(
                    "inputUsdPerMillionTokens must be finite and non-negative");
        }
        if (!Double.isFinite(outputUsdPerMillionTokens) || outputUsdPerMillionTokens < 0) {
            throw new IllegalArgumentException(
                    "outputUsdPerMillionTokens must be finite and non-negative");
        }
    }

    double costFor(long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
        return (inputTokens * inputUsdPerMillionTokens
                        + outputTokens * outputUsdPerMillionTokens)
                / 1_000_000.0;
    }
}