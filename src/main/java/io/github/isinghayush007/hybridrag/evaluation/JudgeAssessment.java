package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Strict judge output plus the pinned judge identity and usage needed for run metadata.
 * Scores are in [0,1]; malformed judge output never becomes a zero-scored assessment.
 */
public record JudgeAssessment(
        double correctness,
        double faithfulness,
        String rationale,
        String model,
        long inputTokens,
        long outputTokens,
        String promptSha256) {

    public JudgeAssessment {
        if (!Double.isFinite(correctness) || correctness < 0.0 || correctness > 1.0) {
            throw new IllegalArgumentException("correctness must be between 0 and 1");
        }
        if (!Double.isFinite(faithfulness) || faithfulness < 0.0 || faithfulness > 1.0) {
            throw new IllegalArgumentException("faithfulness must be between 0 and 1");
        }
        if (rationale == null) {
            throw new IllegalArgumentException("rationale must not be null");
        }
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
        if (promptSha256 == null || promptSha256.isBlank()) {
            throw new IllegalArgumentException("promptSha256 must not be blank");
        }
    }
}