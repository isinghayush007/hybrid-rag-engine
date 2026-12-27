package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import java.nio.file.Path;
import java.util.Map;

final class EvaluationTestFixtures {

    private EvaluationTestFixtures() {
    }

    static RagProperties ragProperties() {
        return new RagProperties(
                new RagProperties.Storage("./data/documents"),
                new RagProperties.Chunking(400, 60),
                new RagProperties.Embedding("text-embedding-3-small", 1536),
                new RagProperties.Qdrant("http://localhost:6333", "document_chunks_v1"),
                new RagProperties.Upload(26214400),
                new RagProperties.Ingestion(4, 100));
    }

    static EvaluationProperties properties(
            boolean enabled,
            String retrievers,
            boolean answerPath,
            boolean confirmPaidRun,
            Path outputDirectory,
            Path corpusManifestPath,
            Path corpusRoot,
            Map<String, ModelPrice> modelPrices) {
        return properties(
                enabled, retrievers, answerPath, confirmPaidRun, outputDirectory,
                corpusManifestPath, corpusRoot, modelPrices, 1, false, false);
    }

    static EvaluationProperties properties(
            boolean enabled,
            String retrievers,
            boolean answerPath,
            boolean confirmPaidRun,
            Path outputDirectory,
            Path corpusManifestPath,
            Path corpusRoot,
            Map<String, ModelPrice> modelPrices,
            int repeats,
            boolean materializeGolden,
            boolean verifyGoldenOnly) {
        return new EvaluationProperties(
                enabled,
                corpusRoot.toString(),
                outputDirectory.resolve("golden.jsonl").toString(),
                outputDirectory.toString(),
                repeats,
                20,
                10,
                outputDirectory.resolve("baseline-lucene").toString(),
                "evaluation_fixed_baseline_v1",
                false,
                confirmPaidRun,
                corpusManifestPath.toString(),
                corpusRoot.resolve("golden-seed-v1.jsonl").toString(),
                corpusRoot.resolve("golden-heading.jsonl").toString(),
                corpusRoot.resolve("golden-fixed.jsonl").toString(),
                corpusRoot.resolve("golden-manifest.json").toString(),
                retrievers,
                answerPath,
                materializeGolden,
                verifyGoldenOnly,
                "judge-model",
                600,
                "evaluation/judge-prompt-v1.txt",
                modelPrices,
                0.0,
                5,
                1,
                10L);
    }
}