package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Offline evaluation configuration. Disabled by default so a normal service start never runs an
 * evaluation. Paths point at the pinned corpus, golden set, and report output; the fixed-size
 * baseline uses its own Lucene directory and Qdrant collection so it cannot pollute production
 * indexes.
 *
 * <p>The original eleven-argument constructor is kept for callers that only configure the
 * original fields; the remaining fields use the defaults documented below.
 */
@ConfigurationProperties("rag.evaluation")
public record EvaluationProperties(
        boolean enabled,
        String corpusPath,
        String goldenPath,
        String outputPath,
        int repeatCount,
        int candidateDepth,
        int metricDepth,
        String baselineLucenePath,
        String baselineQdrantCollection,
        boolean rebuild,
        boolean confirmPaidRun,
        String corpusManifestPath,
        String goldenSeedPath,
        String headingGoldenPath,
        String fixedGoldenPath,
        String goldenManifestPath,
        String retrievers,
        boolean answerPathEnabled,
        boolean materializeGolden,
        boolean verifyGoldenOnly,
        String judgeModel,
        int judgeMaxTokens,
        String judgePromptResource,
        Map<String, ModelPrice> modelPrices,
        double cohereUsdPerQuery,
        int indexingTimeoutSeconds,
        int hnswTimeoutSeconds,
        long pollIntervalMillis) {

    public static final String DEFAULT_RETRIEVERS =
            "fixed-hybrid,bm25,dense,hybrid,hybrid-rerank";
    public static final String DEFAULT_JUDGE_MODEL = "claude-sonnet-5-6";
    public static final int DEFAULT_JUDGE_MAX_TOKENS = 600;
    public static final String DEFAULT_JUDGE_PROMPT = "evaluation/judge-prompt-v1.txt";

    @ConstructorBinding
    public EvaluationProperties(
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
            @DefaultValue("false") boolean confirmPaidRun,
            @DefaultValue("evaluation/corpus-v1.json") String corpusManifestPath,
            @DefaultValue("evaluation/golden-seed-v1.jsonl") String goldenSeedPath,
            @DefaultValue("evaluation/golden-heading.jsonl") String headingGoldenPath,
            @DefaultValue("evaluation/golden-fixed.jsonl") String fixedGoldenPath,
            @DefaultValue("evaluation/golden-manifest.json") String goldenManifestPath,
            @DefaultValue(DEFAULT_RETRIEVERS) String retrievers,
            @DefaultValue("true") boolean answerPathEnabled,
            @DefaultValue("false") boolean materializeGolden,
            @DefaultValue("false") boolean verifyGoldenOnly,
            @DefaultValue(DEFAULT_JUDGE_MODEL) String judgeModel,
            @DefaultValue("600") int judgeMaxTokens,
            @DefaultValue(DEFAULT_JUDGE_PROMPT) String judgePromptResource,
            @DefaultValue Map<String, ModelPrice> modelPrices,
            @DefaultValue("0.0") double cohereUsdPerQuery,
            @DefaultValue("600") int indexingTimeoutSeconds,
            @DefaultValue("300") int hnswTimeoutSeconds,
            @DefaultValue("2000") long pollIntervalMillis) {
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
        this.enabled = enabled;
        this.corpusPath = corpusPath;
        this.goldenPath = goldenPath;
        this.outputPath = outputPath;
        this.repeatCount = repeatCount;
        this.candidateDepth = candidateDepth;
        this.metricDepth = metricDepth;
        this.baselineLucenePath = baselineLucenePath;
        this.baselineQdrantCollection = baselineQdrantCollection;
        this.rebuild = rebuild;
        this.confirmPaidRun = confirmPaidRun;
        this.corpusManifestPath = defaultIfBlank(
                corpusManifestPath, "evaluation/corpus-v1.json");
        this.goldenSeedPath = defaultIfBlank(goldenSeedPath, "evaluation/golden-seed-v1.jsonl");
        this.headingGoldenPath = defaultIfBlank(
                headingGoldenPath, "evaluation/golden-heading.jsonl");
        this.fixedGoldenPath = defaultIfBlank(fixedGoldenPath, "evaluation/golden-fixed.jsonl");
        this.goldenManifestPath = defaultIfBlank(
                goldenManifestPath, "evaluation/golden-manifest.json");
        this.retrievers = defaultIfBlank(retrievers, DEFAULT_RETRIEVERS);
        this.answerPathEnabled = answerPathEnabled;
        this.materializeGolden = materializeGolden;
        this.verifyGoldenOnly = verifyGoldenOnly;
        this.judgeModel = defaultIfBlank(judgeModel, DEFAULT_JUDGE_MODEL);
        if (judgeMaxTokens < 1) {
            throw new IllegalArgumentException("Judge max tokens must be positive");
        }
        this.judgeMaxTokens = judgeMaxTokens;
        this.judgePromptResource = defaultIfBlank(judgePromptResource, DEFAULT_JUDGE_PROMPT);
        this.modelPrices = modelPrices == null ? Map.of() : Map.copyOf(modelPrices);
        if (!Double.isFinite(cohereUsdPerQuery) || cohereUsdPerQuery < 0) {
            throw new IllegalArgumentException("Cohere price must be finite and non-negative");
        }
        this.cohereUsdPerQuery = cohereUsdPerQuery;
        if (indexingTimeoutSeconds < 1 || hnswTimeoutSeconds < 1 || pollIntervalMillis < 1) {
            throw new IllegalArgumentException("Evaluation timeouts must be positive");
        }
        this.indexingTimeoutSeconds = indexingTimeoutSeconds;
        this.hnswTimeoutSeconds = hnswTimeoutSeconds;
        this.pollIntervalMillis = pollIntervalMillis;
    }

    /** Backwards-compatible constructor for the original eleven fields. */
    public EvaluationProperties(
            boolean enabled,
            String corpusPath,
            String goldenPath,
            String outputPath,
            int repeatCount,
            int candidateDepth,
            int metricDepth,
            String baselineLucenePath,
            String baselineQdrantCollection,
            boolean rebuild,
            boolean confirmPaidRun) {
        this(
                enabled,
                corpusPath,
                goldenPath,
                outputPath,
                repeatCount,
                candidateDepth,
                metricDepth,
                baselineLucenePath,
                baselineQdrantCollection,
                rebuild,
                confirmPaidRun,
                "evaluation/corpus-v1.json",
                "evaluation/golden-seed-v1.jsonl",
                "evaluation/golden-heading.jsonl",
                "evaluation/golden-fixed.jsonl",
                "evaluation/golden-manifest.json",
                DEFAULT_RETRIEVERS,
                true,
                false,
                false,
                "claude-sonnet-5-6",
                600,
                DEFAULT_JUDGE_PROMPT,
                Map.of(),
                0.0,
                600,
                300,
                2000L);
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

    public String retrieverSelection() {
        return retrievers;
    }

    public boolean answerPath() {
        return answerPathEnabled;
    }

    public FixedBaseline fixedBaseline() {
        return new FixedBaseline(baselineLucenePath, baselineQdrantCollection);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    public record FixedBaseline(String lucenePath, String qdrantCollection) {
    }
}