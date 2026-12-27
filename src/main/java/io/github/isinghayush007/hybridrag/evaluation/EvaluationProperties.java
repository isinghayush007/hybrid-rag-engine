package io.github.isinghayush007.hybridrag.evaluation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Offline evaluation configuration. Disabled by default so a normal service start never runs an
 * evaluation. Paths point at the pinned corpus, golden set, and report output; the fixed-size
 * baseline uses its own Lucene directory and Qdrant collection so it cannot pollute production
 * indexes.
 */
@ConfigurationProperties("rag.evaluation")
public record EvaluationProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("./data/evaluation/corpus") String corpusPath,
        @DefaultValue("./data/evaluation/golden.jsonl") String goldenPath,
        @DefaultValue("./data/evaluation/output") String outputPath,
        @DefaultValue("1") int repeatCount,
        @DefaultValue("20") int candidateDepth,
        @DefaultValue("10") int metricDepth,
        @DefaultValue("./data/evaluation/lucene-fixed-baseline") String baselineLucenePath,
        @DefaultValue("evaluation_fixed_baseline_v1") String baselineQdrantCollection,
        @DefaultValue("false") boolean rebuild,
        @DefaultValue("false") boolean confirmPaidRun) {

    public EvaluationProperties {
        if (corpusPath == null || corpusPath.isBlank()) {
            throw new IllegalArgumentException("Evaluation corpus path must not be blank");
        }
        if (goldenPath == null || goldenPath.isBlank()) {
            throw new IllegalArgumentException("Evaluation golden path must not be blank");
        }
        if (outputPath == null || outputPath.isBlank()) {
            throw new IllegalArgumentException("Evaluation output path must not be blank");
        }
        if (repeatCount < 1) {
            throw new IllegalArgumentException("Evaluation repeat count must be positive");
        }
        if (candidateDepth < 1) {
            throw new IllegalArgumentException("Evaluation candidate depth must be positive");
        }
        if (metricDepth < 1) {
            throw new IllegalArgumentException("Evaluation metric depth must be positive");
        }
        if (baselineLucenePath == null || baselineLucenePath.isBlank()) {
            throw new IllegalArgumentException("Fixed baseline Lucene path must not be blank");
        }
        if (baselineQdrantCollection == null || baselineQdrantCollection.isBlank()) {
            throw new IllegalArgumentException("Fixed baseline Qdrant collection must not be blank");
        }
    }

    public String goldenSetPath() {
        return goldenPath;
    }

    public String outputDirectory() {
        return outputPath;
    }

    public int repeats() {
        return repeatCount;
    }

    public String fixedBaselineLucenePath() {
        return baselineLucenePath;
    }

    public String fixedBaselineQdrantCollection() {
        return baselineQdrantCollection;
    }

    public boolean rebuildBaseline() {
        return rebuild;
    }

    public boolean paidRunConfirmed() {
        return confirmPaidRun;
    }

    public FixedBaseline fixedBaseline() {
        return new FixedBaseline(baselineLucenePath, baselineQdrantCollection);
    }

    public record FixedBaseline(String lucenePath, String qdrantCollection) {
    }
}