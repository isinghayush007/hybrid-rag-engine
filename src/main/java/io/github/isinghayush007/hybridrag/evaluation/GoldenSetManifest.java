package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Deterministic provenance for the two golden projections.
 *
 * <p>The corpus hash pins the input bytes, each projection records its chunking/index config, and
 * the projection file hashes make stale or hand-edited golden files fail validation.
 */
public record GoldenSetManifest(
        String datasetVersion,
        String corpusManifestSha256,
        int questionCount,
        Projection heading,
        Projection fixed) {

    public record Projection(
            String file,
            String sha256,
            String parserVersion,
            String chunkingStrategy,
            int maxTokens,
            int overlapTokens,
            String indexConfigHash,
            String configSha256,
            int chunkCount) {
    }
}