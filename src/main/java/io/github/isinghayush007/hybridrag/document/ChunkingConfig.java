package io.github.isinghayush007.hybridrag.document;

public record ChunkingConfig(int maxTokens, int overlapTokens) {

    public static final int DEFAULT_MAX_TOKENS = 400;
    public static final int DEFAULT_OVERLAP_TOKENS = 60;

    public ChunkingConfig {
        if (maxTokens < 1) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        if (overlapTokens < 0 || overlapTokens >= maxTokens) {
            throw new IllegalArgumentException("overlapTokens must be between 0 and maxTokens");
        }
    }

    public static ChunkingConfig defaults() {
        return new ChunkingConfig(DEFAULT_MAX_TOKENS, DEFAULT_OVERLAP_TOKENS);
    }
}
