package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.answer.AnswerExecution;
import io.github.isinghayush007.hybridrag.answer.AnswerModels;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.Citation;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.ModelIds;
import io.github.isinghayush007.hybridrag.answer.ClaudeProperties;
import io.github.isinghayush007.hybridrag.answer.GroundedAnswerService;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiProperties;
import io.github.isinghayush007.hybridrag.rerank.CohereProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;

class DefaultEvaluationRunnerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-27T00:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    private final EvaluationCorpusIndexer corpusIndexer = mock(EvaluationCorpusIndexer.class);
    private final EvaluationGoldenSetPreparer goldenSetPreparer =
            mock(EvaluationGoldenSetPreparer.class);
    private final EvaluationRetriever retriever = mock(EvaluationRetriever.class);
    private final GroundedAnswerService answerService = mock(GroundedAnswerService.class);
    private final EvaluationJudgeClient judgeClient = mock(EvaluationJudgeClient.class);
    private final Map<String, ModelPrice> prices = Map.of(
            "answer-model", new ModelPrice(1.0, 2.0),
            "judge-model", new ModelPrice(3.0, 4.0));
    private final EvaluationAnswerPathEvaluator answerPathEvaluator =
            new EvaluationAnswerPathEvaluator(
                    answerService, judgeClient, new EvaluationCostCalculator(prices, 0.10));

    private Path outputDirectory;
    private GoldenSetMaterializer.Config materializerConfig;
    private EvaluationCorpusIndexer.PreparedCorpus corpus;
    private EvaluationGoldenSetPreparer.PreparedGoldenSet golden;

    @BeforeEach
    void setUp() throws Exception {
        outputDirectory = tempDir.resolve("output");
        materializerConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(400, 60),
                new ChunkingConfig(400, 60),
                "heading-config-hash",
                "fixed-config-hash");
        corpus = new EvaluationCorpusIndexer.PreparedCorpus(
                new CorpusManifest("test-v1", List.of()),
                "c".repeat(64),
                tempDir.resolve("corpus"),
                materializerConfig,
                false,
                false);
        GoldenSetManifest.Projection projection = new GoldenSetManifest.Projection(
                "golden-heading.jsonl", "a".repeat(64), "1", "heading-aware",
                400, 60, "heading-config-hash", "b".repeat(64), 10);
        GoldenSetManifest manifest = new GoldenSetManifest(
                "test-v1", "c".repeat(64), 2, projection, projection);
        golden = new EvaluationGoldenSetPreparer.PreparedGoldenSet(
                List.of(
                        new GoldenExample("Q1", "A1", List.of("h1"), "direct-factual", true),
                        new GoldenExample("Q2", "A2", List.of("h2"), "multi-section", true)),
                List.of(
                        new GoldenExample("Q1", "A1", List.of("f1"), "direct-factual", true),
                        new GoldenExample("Q2", "A2", List.of("f2"), "multi-section", true)),
                manifest,
                "d".repeat(64),
                tempDir);
        when(goldenSetPreparer.materializerConfig()).thenReturn(materializerConfig);
        when(goldenSetPreparer.prepare(any())).thenReturn(golden);
        when(corpusIndexer.prepare(any(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(corpus);
        when(corpusIndexer.loadVerifiedCorpus(any())).thenReturn(corpus);
        when(judgeClient.model()).thenReturn("judge-model");
        when(judgeClient.promptSha256()).thenReturn("e".repeat(64));
        when(judgeClient.promptResource()).thenReturn("evaluation/judge-prompt-v1.txt");
        when(judgeClient.judge(anyString(), anyString(), anyString(), anyList()))
                .thenReturn(Mono.just(new JudgeAssessment(
                        0.9, 0.8, "supported", "judge-model", 50, 10, "e".repeat(64))));
        when(answerService.askForEvaluation(anyString(), anyString()))
                .thenReturn(Mono.just(answeredExecution()));
        when(retriever.retrieveExactBaseline(anyString(), anyInt()))
                .thenReturn(Mono.just(ModeRetrievalResult.success(
                        List.of("h1", "h2"), 3, List.of())));
        when(retriever.retrieve(anyString(), any(RetrievalMode.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> {
                    RetrievalMode mode = invocation.getArgument(1);
                    List<String> ids = mode == RetrievalMode.FIXED_SIZE_BASELINE
                            ? List.of("f1", "f2")
                            : List.of("h1", "h2");
                    return Mono.just(ModeRetrievalResult.success(ids, 7, List.of()));
                });
    }

    @Test
    void disabledRunnerIsANoOp() throws Exception {
        EvaluationProperties properties = properties(
                false, "bm25", false, false, 1, false, false);

        runner(properties, "", "", "").run(properties);

        verifyNoInteractions(
                corpusIndexer, goldenSetPreparer, retriever, answerService, judgeClient);
        assertThat(Files.exists(outputDirectory)).isFalse();
    }

    @Test
    void paidGuardFailsBeforeSetupWhenConfirmationIsMissing() {
        EvaluationProperties properties = properties(
                true, "bm25", true, false, 1, false, false);

        assertThatThrownBy(() -> runner(properties, "openai", "cohere", "anthropic")
                .run(properties))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("confirm-paid-run");
        verifyNoInteractions(corpusIndexer, retriever, answerService);
    }

    @Test
    void retrieverSelectionRunsOnlySelectedModes() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25,dense", false, false, 1, false, false);

        runner(properties, "openai", "", "").run(properties);

        JsonNode root = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile());
        assertThat(root.get("runs")).hasSize(2);
        assertThat(root.get("runs").get(0).get("name").asText()).isEqualTo("bm25-only");
        assertThat(root.get("runs").get(1).get("name").asText()).isEqualTo("dense-only");
        verify(retriever, never()).retrieve(
                anyString(), eq(RetrievalMode.HYBRID_RRF), anyInt(), anyInt());
        verify(retriever, never()).retrieve(
                anyString(), eq(RetrievalMode.HYBRID_RRF_RERANK), anyInt(), anyInt());
        verify(retriever, never()).retrieve(
                anyString(), eq(RetrievalMode.FIXED_SIZE_BASELINE), anyInt(), anyInt());
        JsonNode bm25 = root.get("runs").get(0).get("results").get(0);
        assertThat(bm25.get("exactChunkIds")).hasSize(0);
        assertThat(bm25.get("annRecallAt10").isNull()).isTrue();
        JsonNode dense = root.get("runs").get(1).get("results").get(0);
        assertThat(dense.get("exactChunkIds").get(0).asText()).isEqualTo("h1");
        assertThat(dense.get("annRecallAt10").asDouble()).isEqualTo(1.0);
    }

    @Test
    void fixedBaselineOnlyDoesNotUseProductionExactBaseline() throws Exception {
        EvaluationProperties properties = properties(
                true, "fixed-hybrid", false, false, 1, false, false);

        runner(properties, "openai", "", "").run(properties);

        verify(retriever, never()).retrieveExactBaseline(anyString(), anyInt());
        verify(corpusIndexer).prepare(
                eq(materializerConfig), eq(true), eq(false), eq(true));
        JsonNode run = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile())
                .get("runs").get(0);
        assertThat(run.get("results").get(0).get("exactChunkIds")).hasSize(0);
        assertThat(run.get("results").get(0).get("annRecallAt10").isNull()).isTrue();
        assertThat(run.get("overall").get("annRecallAt10").isNull()).isTrue();
    }

    @Test
    void fixedBaselineWithBm25UsesSparseProductionIndexing() throws Exception {
        EvaluationProperties properties = properties(
                true, "fixed-hybrid,bm25", false, false, 1, false, false);

        runner(properties, "openai", "", "").run(properties);

        verify(corpusIndexer).prepare(
                eq(materializerConfig), eq(true), eq(false), eq(true));
        verify(retriever, never()).retrieveExactBaseline(anyString(), anyInt());
    }

    @Test
    void fixedBaselineUsesFixedGoldIdsAndProductionModesUseHeadingIds() throws Exception {
        EvaluationProperties properties = properties(
                true, "fixed-hybrid,bm25", false, false, 1, false, false);

        runner(properties, "openai", "", "").run(properties);

        JsonNode runs = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile())
                .get("runs");
        assertThat(runs.get(0).get("name").asText()).isEqualTo("fixed-size-baseline");
        assertThat(runs.get(0).get("results").get(0).get("goldChunkIds").get(0).asText())
                .isEqualTo("f1");
        assertThat(runs.get(0).get("results").get(0).get("recallAt10").asDouble())
                .isEqualTo(1.0);
        assertThat(runs.get(0).get("results").get(0).get("exactChunkIds")).hasSize(0);
        assertThat(runs.get(0).get("results").get(0).get("annRecallAt10").isNull())
                .isTrue();
        assertThat(runs.get(1).get("results").get(0).get("goldChunkIds").get(0).asText())
                .isEqualTo("h1");
        assertThat(runs.get(1).get("results").get(0).get("recallAt10").asDouble())
                .isEqualTo(1.0);
        assertThat(runs.get(1).get("results").get(0).get("exactChunkIds")).hasSize(0);
        assertThat(runs.get(1).get("results").get(0).get("annRecallAt10").isNull())
                .isTrue();
    }

    @Test
    void retrievalOnlyRowsHaveNullAnswerOutcomesAndMetrics() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", false, false, 1, false, false);

        runner(properties, "", "", "").run(properties);

        JsonNode run = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile())
                .get("runs").get(0);
        JsonNode row = run.get("results").get(0);
        assertThat(row.get("outcome").isNull()).isTrue();
        assertThat(row.get("abstentionCorrect").isNull()).isTrue();
        assertThat(row.get("answer").isNull()).isTrue();
        assertThat(row.get("answerCorrectness").isNull()).isTrue();
        assertThat(row.get("faithfulness").isNull()).isTrue();
        assertThat(run.get("overall").get("abstentionAccuracy").isNull()).isTrue();
        assertThat(run.get("overall").get("citationAccuracy").isNull()).isTrue();
        assertThat(run.get("overall").get("answerCorrectness").isNull()).isTrue();
        assertThat(run.get("overall").get("faithfulness").isNull()).isTrue();
        assertThat(run.get("overall").get("abstentionScoredCount").asInt()).isZero();
    }

    @Test
    void answerPathWiringCapturesServingAndJudgeMetricsSeparately() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", true, true, 1, false, false);

        runner(properties, "openai", "cohere", "anthropic").run(properties);

        JsonNode root = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile());
        JsonNode answerRun = root.get("runs").get(1);
        assertThat(answerRun.get("name").asText()).isEqualTo("answer-path");
        assertThat(answerRun.get("judgeCostUsd").asDouble()).isGreaterThan(0.0);
        JsonNode row = answerRun.get("results").get(0);
        assertThat(row.get("outcome").asText()).isEqualTo("ANSWERED");
        assertThat(row.get("answerCorrectness").asDouble()).isEqualTo(0.9);
        assertThat(row.get("faithfulness").asDouble()).isEqualTo(0.8);
        assertThat(row.get("citationAccuracy").asDouble()).isEqualTo(1.0);
        assertThat(row.get("answerModel").asText()).isEqualTo("answer-model");
        assertThat(row.get("estimatedCostUsd").asDouble()).isGreaterThan(0.0);
        assertThat(root.get("metadata").get("judgeCostUsd").asDouble()).isGreaterThan(0.0);
        verify(answerService).askForEvaluation(eq("Q1"), anyString());
        verify(judgeClient).judge(eq("Q1"), eq("A1"), anyString(), anyList());
    }

    @Test
    void repeatsWritePerRepeatReportsAndNoiseSummary() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", false, false, 2, false, false);

        runner(properties, "", "", "").run(properties);

        assertThat(Files.exists(outputDirectory.resolve("repeat-1.json"))).isTrue();
        assertThat(Files.exists(outputDirectory.resolve("repeat-1.md"))).isTrue();
        assertThat(Files.exists(outputDirectory.resolve("repeat-2.json"))).isTrue();
        assertThat(Files.exists(outputDirectory.resolve("repeat-2.md"))).isTrue();
        JsonNode noise = MAPPER.readTree(outputDirectory.resolve("noise-summary.json").toFile());
        assertThat(noise.get("repeatCount").asInt()).isEqualTo(2);
        JsonNode overall = noise.get("runs").get(0).get("overall").get("recallAt10");
        assertThat(overall.get("samples").asInt()).isEqualTo(2);
        assertThat(overall.get("mean").asDouble()).isEqualTo(1.0);
        assertThat(overall.get("min").asDouble()).isEqualTo(1.0);
        assertThat(overall.get("max").asDouble()).isEqualTo(1.0);
        assertThat(overall.get("stddev").asDouble()).isZero();
        assertThat(noise.get("runs").get(0).get("byCategory").get("direct-factual")
                .get("ndcgAt10").get("mean").asDouble()).isEqualTo(1.0);
        assertThat(Files.readString(outputDirectory.resolve("noise-summary.md")))
                .contains("Evaluation noise summary")
                .contains("direct-factual");
    }

    @Test
    void reportContainsHashesDepthSemanticsAndMetadata() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", false, false, 1, false, false);

        runner(properties, "", "", "").run(properties);

        JsonNode metadata = MAPPER.readTree(outputDirectory.resolve("repeat-1.json").toFile())
                .get("metadata");
        assertThat(metadata.get("datasetVersion").asText()).isEqualTo("test-v1");
        assertThat(metadata.get("corpusManifestSha256").asText()).hasSize(64);
        assertThat(metadata.get("goldenManifestSha256").asText()).hasSize(64);
        assertThat(metadata.get("indexConfigHash").asText()).isNotBlank();
        assertThat(metadata.get("fixedIndexConfigHash").asText())
                .isEqualTo("fixed-config-hash");
        assertThat(metadata.get("modelConfigSha256").asText()).hasSize(64);
        assertThat(metadata.get("judgePromptSha256").asText()).hasSize(64);
        assertThat(metadata.get("answerPromptSha256").asText()).hasSize(64);
        assertThat(metadata.get("rerankModel").asText()).isEqualTo("rerank-v3.5");
        assertThat(metadata.get("candidateDepth").asInt()).isEqualTo(20);
        assertThat(metadata.get("metricDepth").asInt()).isEqualTo(10);
        assertThat(metadata.get("retrievalDepthSemantics").asText())
                .contains("candidateDepth")
                .contains("metricDepth");
        assertThat(metadata.get("repeat").asInt()).isEqualTo(1);
        assertThat(Files.readString(outputDirectory.resolve("repeat-1.md")))
                .contains("## Run metadata")
                .contains("retrievalDepthSemantics");
    }

    @Test
    void verifyGoldenOnlySkipsIndexingAndReports() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", false, false, 1, false, true);

        runner(properties, "", "", "").run(properties);

        verify(corpusIndexer).loadVerifiedCorpus(materializerConfig);
        verify(corpusIndexer, never()).prepare(any(), anyBoolean(), anyBoolean(), anyBoolean());
        verifyNoInteractions(retriever);
        assertThat(Files.exists(outputDirectory.resolve("repeat-1.json"))).isFalse();
    }

    @Test
    void setupFailurePropagatesAndWritesNoReport() throws Exception {
        EvaluationProperties properties = properties(
                true, "bm25", false, false, 1, false, false);
        when(corpusIndexer.prepare(any(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenThrow(new EvaluationSetupException("corpus is missing"));

        assertThatThrownBy(() -> runner(properties, "", "", "").run(properties))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("corpus is missing");
        assertThat(Files.exists(outputDirectory.resolve("repeat-1.json"))).isFalse();
    }

    private DefaultEvaluationRunner runner(
            EvaluationProperties properties,
            String openAiKey,
            String cohereKey,
            String anthropicKey) {
        RagProperties ragProperties = EvaluationTestFixtures.ragProperties();
        return new DefaultEvaluationRunner(
                corpusIndexer,
                goldenSetPreparer,
                retriever,
                answerPathEvaluator,
                judgeClient,
                new ClaudeProperties(
                        anthropicKey, "https://anthropic.example", "answer-model", 1200, 30000),
                new OpenAiProperties(openAiKey, "https://openai.example"),
                new CohereProperties(
                        cohereKey, "https://cohere.example", "rerank-v3.5", 5, 4000),
                ragProperties,
                new IndexConfig(ragProperties),
                new ReportWriter(),
                CLOCK);
    }

    private EvaluationProperties properties(
            boolean enabled,
            String retrievers,
            boolean answerPath,
            boolean confirmPaidRun,
            int repeats,
            boolean materializeGolden,
            boolean verifyGoldenOnly) {
        return EvaluationTestFixtures.properties(
                enabled,
                retrievers,
                answerPath,
                confirmPaidRun,
                outputDirectory,
                tempDir.resolve("corpus-v1.json"),
                tempDir.resolve("corpus"),
                prices,
                repeats,
                materializeGolden,
                verifyGoldenOnly);
    }

    private static AnswerExecution answeredExecution() {
        Citation citation = new Citation(
                "h1", "doc-1", "version-1", "test://doc-1", List.of("Guide"),
                1, 1, 0.5, 0.9);
        AskResponse response = new AskResponse(
                AnswerModels.ANSWERED,
                "The answer is A1 [h1].",
                null,
                List.of(citation),
                List.of(),
                new ModelIds("text-embedding-3-small", "rerank-v3.5", "answer-model"),
                "trace");
        return new AnswerExecution(
                response,
                List.of("h1", "h2", "h3", "h4", "h5", "h6", "h7", "h8", "h9", "h10"),
                List.of("passage"),
                "answer-model",
                100,
                20,
                1,
                1,
                List.of());
    }
}