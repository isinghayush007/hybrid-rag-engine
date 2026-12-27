package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.answer.ClaudeProperties;
import io.github.isinghayush007.hybridrag.answer.GroundedAnswerService;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiProperties;
import io.github.isinghayush007.hybridrag.evaluation.EvaluationGoldenSetPreparer.PreparedGoldenSet;
import io.github.isinghayush007.hybridrag.evaluation.EvaluationCorpusIndexer.PreparedCorpus;
import io.github.isinghayush007.hybridrag.rerank.CohereProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * On-demand evaluation runner: prepares the corpus/golden set once, runs the selected retrieval
 * modes (and optionally the answer path) for each repeat, and writes per-repeat reports plus a
 * noise summary.
 *
 * <p>No quality gate is applied: metrics are reported as measured. Setup failures (missing
 * corpus/goldens, credentials, prices, failed ingestion, missing HNSW) throw before any report is
 * written so the process exits nonzero.
 */
@Service
public class DefaultEvaluationRunner implements EvaluationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultEvaluationRunner.class);
    private static final String ANSWER_PATH_RUN = "answer-path";

    private final EvaluationCorpusIndexer corpusIndexer;
    private final EvaluationGoldenSetPreparer goldenSetPreparer;
    private final EvaluationRetriever retriever;
    private final EvaluationAnswerPathEvaluator answerPathEvaluator;
    private final EvaluationJudgeClient judgeClient;
    private final ClaudeProperties claudeProperties;
    private final OpenAiProperties openAiProperties;
    private final CohereProperties cohereProperties;
    private final RagProperties ragProperties;
    private final IndexConfig indexConfig;
    private final ReportWriter reportWriter;
    private final Clock clock;

    @Autowired
    public DefaultEvaluationRunner(
            EvaluationCorpusIndexer corpusIndexer,
            EvaluationGoldenSetPreparer goldenSetPreparer,
            EvaluationRetriever retriever,
            EvaluationAnswerPathEvaluator answerPathEvaluator,
            EvaluationJudgeClient judgeClient,
            ClaudeProperties claudeProperties,
            OpenAiProperties openAiProperties,
            CohereProperties cohereProperties,
            RagProperties ragProperties,
            IndexConfig indexConfig,
            ReportWriter reportWriter,
            Clock clock) {
        this.corpusIndexer = corpusIndexer;
        this.goldenSetPreparer = goldenSetPreparer;
        this.retriever = retriever;
        this.answerPathEvaluator = answerPathEvaluator;
        this.judgeClient = judgeClient;
        this.claudeProperties = claudeProperties;
        this.openAiProperties = openAiProperties;
        this.cohereProperties = cohereProperties;
        this.ragProperties = ragProperties;
        this.indexConfig = indexConfig;
        this.reportWriter = reportWriter;
        this.clock = clock;
    }

    @Override
    public void run(EvaluationProperties properties) throws Exception {
        if (properties == null) {
            throw new IllegalArgumentException("properties must not be null");
        }
        if (!properties.enabled()) {
            LOGGER.info("rag.evaluation.enabled=false; evaluation runner is a no-op");
            return;
        }
        EvaluationRetrieverSelection selection = EvaluationRetrieverSelection.from(properties);
        GoldenSetMaterializer.Config materializerConfig = goldenSetPreparer.materializerConfig();

        if (properties.verifyGoldenOnly()) {
            PreparedCorpus corpus = corpusIndexer.loadVerifiedCorpus(materializerConfig);
            PreparedGoldenSet golden = goldenSetPreparer.prepare(corpus);
            LOGGER.info(
                    "Golden verification passed: {} questions (dataset {})",
                    golden.heading().size(), golden.manifest().datasetVersion());
            return;
        }

        RunPlan plan = plan(properties, selection);
        PreparedCorpus corpus = corpusIndexer.prepare(
                materializerConfig,
                selection.requiresBaselineIndex(),
                plan.requiresHnsw(),
                plan.sparseOnly());
        PreparedGoldenSet golden = goldenSetPreparer.prepare(corpus);
        if (golden.heading().size() != golden.fixed().size()) {
            throw new EvaluationSetupException(
                    "Golden projections have different sizes: heading="
                            + golden.heading().size() + ", fixed=" + golden.fixed().size());
        }
        Path outputDirectory = Path.of(properties.outputPath());
        Files.createDirectories(outputDirectory);

        List<EvaluationReport> reports = new ArrayList<>();
        for (int repeat = 1; repeat <= properties.repeats(); repeat++) {
            EvaluationReport report = runRepeat(
                    properties, plan, corpus, golden, materializerConfig, repeat);
            reports.add(report);
            writeRepeat(outputDirectory, repeat, report);
            LOGGER.info(
                    "Wrote evaluation repeat {}/{} to {}",
                    repeat, properties.repeats(), outputDirectory);
        }
        EvaluationNoiseSummary noise = EvaluationNoiseSummarizer.summarize(
                reports, noiseMetadata(properties, selection, materializerConfig, corpus, golden));
        Files.writeString(
                outputDirectory.resolve("noise-summary.json"),
                EvaluationNoiseSummarizer.toJson(noise),
                StandardCharsets.UTF_8);
        Files.writeString(
                outputDirectory.resolve("noise-summary.md"),
                EvaluationNoiseSummarizer.toMarkdown(noise),
                StandardCharsets.UTF_8);
        LOGGER.info("Evaluation complete; reports are in {}", outputDirectory);
    }

    private RunPlan plan(
            EvaluationProperties properties, EvaluationRetrieverSelection selection) {
        boolean answerPath = properties.answerPathEnabled();
        if (answerPath) {
            if (!properties.paidRunConfirmed()) {
                throw new EvaluationSetupException(
                        "Answer-path evaluation requires rag.evaluation.confirm-paid-run=true "
                                + "(or --confirm-paid) because it calls hosted answer and judge APIs.");
            }
            requireKey(openAiProperties.apiKey(), "OPENAI_API_KEY");
            requireKey(cohereProperties.apiKey(), "COHERE_API_KEY");
            requireKey(claudeProperties.apiKey(), "ANTHROPIC_API_KEY");
            requirePrice(properties, claudeProperties.model(), "answer");
            requirePrice(properties, judgeClient.model(), "judge");
        } else {
            if (selection.requiresEmbeddings()) {
                requireKey(openAiProperties.apiKey(), "OPENAI_API_KEY");
            }
            if (selection.requiresRerank()) {
                requireKey(cohereProperties.apiKey(), "COHERE_API_KEY");
            }
        }
        boolean productionDense = selection.includes(RetrievalMode.DENSE_ONLY)
                || selection.includes(RetrievalMode.HYBRID_RRF)
                || selection.includes(RetrievalMode.HYBRID_RRF_RERANK)
                || answerPath;
        return new RunPlan(
                selection,
                answerPath,
                // Production dense indexing is only needed when a production dense mode (or
                // the answer path) is selected. The fixed baseline has its own dense store.
                !productionDense,
                productionDense,
                productionDense);
    }

    private EvaluationReport runRepeat(
            EvaluationProperties properties,
            RunPlan plan,
            PreparedCorpus corpus,
            PreparedGoldenSet golden,
            GoldenSetMaterializer.Config materializerConfig,
            int repeat) {
        Map<RetrievalMode, List<QuestionEvaluation>> rows = new LinkedHashMap<>();
        for (RetrievalMode mode : plan.selection().modes()) {
            rows.put(mode, new ArrayList<>());
        }
        List<QuestionEvaluation> answerRows = new ArrayList<>();
        double judgeCostUsd = 0.0;
        int exactFailures = 0;

        for (int index = 0; index < golden.heading().size(); index++) {
            GoldenExample heading = golden.heading().get(index);
            GoldenExample fixed = golden.fixed().get(index);
            ModeRetrievalResult exact = null;
            if (plan.requiresExact()) {
                exact = retriever
                        .retrieveExactBaseline(heading.question(), properties.metricDepth())
                        .block(timeout(properties));
                if (exact == null) {
                    exact = ModeRetrievalResult.failure(0, "exact baseline returned no result");
                }
                if (exact.error() != null) {
                    exactFailures++;
                    LOGGER.warn(
                            "Exact baseline failed for question {}: {}",
                            index + 1, exact.error());
                }
            }
            for (RetrievalMode mode : plan.selection().modes()) {
                ModeRetrievalResult result = retriever
                        .retrieve(
                                heading.question(),
                                mode,
                                properties.candidateDepth(),
                                properties.metricDepth())
                        .block(timeout(properties));
                if (result == null) {
                    result = ModeRetrievalResult.failure(0, "retriever returned no result");
                }
                GoldenExample gold = mode == RetrievalMode.FIXED_SIZE_BASELINE ? fixed : heading;
                // Production exact IDs are only meaningful for Qdrant-backed production modes.
                // BM25 has no HNSW baseline and the fixed baseline uses different chunk IDs.
                ModeRetrievalResult exactForMode = usesProductionDense(mode) ? exact : null;
                rows.get(mode).add(retrievalRow(gold, result, exactForMode));
            }
            if (plan.answerPath()) {
                String traceId = "evaluation-repeat-" + repeat + "-question-" + (index + 1);
                AnswerPathEvaluation answerPath;
                try {
                    answerPath = answerPathEvaluator
                            .evaluate(heading, traceId)
                            .block(timeout(properties));
                } catch (RuntimeException error) {
                    throw new EvaluationSetupException(
                            "Answer-path evaluation failed for question " + (index + 1)
                                    + " ('" + heading.question() + "'): " + rootMessage(error),
                            error);
                }
                if (answerPath == null) {
                    throw new EvaluationSetupException(
                            "Answer-path evaluation returned no result for question " + (index + 1));
                }
                judgeCostUsd += answerPath.judgeCostUsd();
                answerRows.add(answerPath.toQuestionEvaluation(
                        heading,
                        exact == null ? List.of() : exact.chunkIds(),
                        annRecall(exact, answerPath.execution().retrievedChunkIds())));
            }
        }

        List<EvaluationRun> runs = new ArrayList<>();
        for (Map.Entry<RetrievalMode, List<QuestionEvaluation>> entry : rows.entrySet()) {
            runs.add(new EvaluationRun(entry.getKey().id(), entry.getValue()));
        }
        if (plan.answerPath()) {
            runs.add(new EvaluationRun(
                    ANSWER_PATH_RUN, answerRows, null, null, judgeCostUsd));
        }
        Map<String, Object> metadata = metadata(
                properties,
                plan,
                corpus,
                golden,
                materializerConfig,
                repeat,
                judgeCostUsd,
                exactFailures);
        return new EvaluationReport(runs, metadata);
    }

    private static QuestionEvaluation retrievalRow(
            GoldenExample gold, ModeRetrievalResult result, ModeRetrievalResult exact) {
        List<String> goldIds = gold.goldChunkIds();
        Double recall = goldIds.isEmpty()
                ? null
                : Metrics.recallAt10(result.chunkIds(), goldIds);
        Double ndcg = goldIds.isEmpty()
                ? null
                : Metrics.ndcgAt10(result.chunkIds(), goldIds);
        return new QuestionEvaluation(
                gold.question(),
                gold.category(),
                gold.answerable(),
                null,
                null,
                result.chunkIds(),
                goldIds,
                recall,
                ndcg,
                exact == null ? List.of() : exact.chunkIds(),
                annRecall(exact, result.chunkIds()),
                List.of(),
                null,
                null,
                null,
                result.latencyMs(),
                null,
                0,
                0,
                0.0,
                result.degraded(),
                result.error());
    }

    private static Double annRecall(ModeRetrievalResult exact, List<String> rankedChunkIds) {
        if (exact == null || exact.error() != null || exact.chunkIds().isEmpty()) {
            return null;
        }
        return Metrics.annRecallAt10(rankedChunkIds, exact.chunkIds());
    }

    private static boolean usesProductionDense(RetrievalMode mode) {
        return mode == RetrievalMode.DENSE_ONLY
                || mode == RetrievalMode.HYBRID_RRF
                || mode == RetrievalMode.HYBRID_RRF_RERANK;
    }

    private Map<String, Object> metadata(
            EvaluationProperties properties,
            RunPlan plan,
            PreparedCorpus corpus,
            PreparedGoldenSet golden,
            GoldenSetMaterializer.Config materializerConfig,
            int repeat,
            double judgeCostUsd,
            int exactFailures) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("datasetVersion", corpus.manifest().datasetVersion());
        metadata.put("corpusManifestSha256", corpus.corpusManifestSha256());
        metadata.put("datasetSha256", corpus.corpusManifestSha256());
        metadata.put("goldenManifestSha256", golden.manifestSha256());
        metadata.put("indexConfigHash", indexConfig.hash());
        metadata.put("configSha256", indexConfig.hash());
        metadata.put("fixedIndexConfigHash", materializerConfig.fixedIndexConfigHash());
        metadata.put("chunkingConfigSha256", Hashing.sha256(String.join(
                "|",
                Integer.toString(materializerConfig.headingChunking().maxTokens()),
                Integer.toString(materializerConfig.headingChunking().overlapTokens()),
                Integer.toString(materializerConfig.fixedChunking().maxTokens()),
                Integer.toString(materializerConfig.fixedChunking().overlapTokens()))));
        metadata.put("embeddingModel", ragProperties.embedding().model());
        metadata.put("answerModel", claudeProperties.model());
        metadata.put("judgeModel", judgeClient.model());
        metadata.put("rerankModel", cohereProperties.model());
        metadata.put("modelConfigSha256", Hashing.sha256(String.join(
                "|",
                ragProperties.embedding().model(),
                claudeProperties.model(),
                judgeClient.model(),
                cohereProperties.model(),
                GroundedAnswerService.systemPrompt())));
        metadata.put("modelSha256", metadata.get("modelConfigSha256"));
        metadata.put("answerPromptSha256",
                Hashing.sha256(GroundedAnswerService.systemPrompt()));
        metadata.put("judgePromptResource", judgeClient.promptResource());
        metadata.put("judgePromptSha256", judgeClient.promptSha256());
        metadata.put("promptSha256", judgeClient.promptSha256());
        metadata.put("retrievers", plan.selection().modes().stream()
                .map(RetrievalMode::id).toList());
        metadata.put("candidateDepth", properties.candidateDepth());
        metadata.put("metricDepth", properties.metricDepth());
        metadata.put("retrievalDepthSemantics",
                "candidateDepth is the per-branch candidate cutoff; metricDepth is the ranking "
                        + "cutoff; Recall@10/nDCG@10/ANN recall@10 use the first 10 distinct "
                        + "chunk IDs of that ranking and exact baseline search uses metricDepth.");
        metadata.put("answerPath", plan.answerPath());
        metadata.put("judgeCostUsd", judgeCostUsd);
        metadata.put("exactSearchFailures", exactFailures);
        metadata.put("repeat", repeat);
        metadata.put("repeatCount", properties.repeats());
        metadata.put("generatedAt", clock.instant().toString());
        return metadata;
    }

    private Map<String, Object> noiseMetadata(
            EvaluationProperties properties,
            EvaluationRetrieverSelection selection,
            GoldenSetMaterializer.Config materializerConfig,
            PreparedCorpus corpus,
            PreparedGoldenSet golden) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("datasetVersion", corpus.manifest().datasetVersion());
        metadata.put("corpusManifestSha256", corpus.corpusManifestSha256());
        metadata.put("datasetSha256", corpus.corpusManifestSha256());
        metadata.put("goldenManifestSha256", golden.manifestSha256());
        metadata.put("indexConfigHash", indexConfig.hash());
        metadata.put("configSha256", indexConfig.hash());
        metadata.put("fixedIndexConfigHash", materializerConfig.fixedIndexConfigHash());
        metadata.put("embeddingModel", ragProperties.embedding().model());
        metadata.put("answerModel", claudeProperties.model());
        metadata.put("judgeModel", judgeClient.model());
        metadata.put("rerankModel", cohereProperties.model());
        metadata.put("modelSha256", Hashing.sha256(String.join(
                "|",
                ragProperties.embedding().model(),
                claudeProperties.model(),
                judgeClient.model(),
                cohereProperties.model(),
                GroundedAnswerService.systemPrompt())));
        metadata.put("answerPromptSha256",
                Hashing.sha256(GroundedAnswerService.systemPrompt()));
        metadata.put("judgePromptSha256", judgeClient.promptSha256());
        metadata.put("promptSha256", judgeClient.promptSha256());
        metadata.put("retrievers", selection.modes().stream().map(RetrievalMode::id).toList());
        metadata.put("candidateDepth", properties.candidateDepth());
        metadata.put("metricDepth", properties.metricDepth());
        metadata.put("repeatCount", properties.repeats());
        return metadata;
    }

    private void writeRepeat(Path outputDirectory, int repeat, EvaluationReport report)
            throws IOException {
        reportWriter.writeJson(report, outputDirectory.resolve("repeat-" + repeat + ".json"));
        reportWriter.writeMarkdown(report, outputDirectory.resolve("repeat-" + repeat + ".md"));
    }

    private static void requirePrice(
            EvaluationProperties properties, String model, String role) {
        if (!properties.modelPrices().containsKey(model)) {
            throw new EvaluationSetupException(
                    "No token price configured for " + role + " model '" + model
                            + "'. Set rag.evaluation.model-prices." + model
                            + ".input-usd-per-million-tokens and output-usd-per-million-tokens.");
        }
    }

    private static void requireKey(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new EvaluationSetupException(
                    name + " is required for the selected evaluation run. "
                            + "Set it in the environment or use --retrieval-only --retrievers bm25.");
        }
    }

    private static Duration timeout(EvaluationProperties properties) {
        return Duration.ofSeconds(properties.indexingTimeoutSeconds());
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : current.getClass().getSimpleName() + ": " + message;
    }

    private record RunPlan(
            EvaluationRetrieverSelection selection,
            boolean answerPath,
            boolean sparseOnly,
            boolean requiresExact,
            boolean requiresHnsw) {
    }
}