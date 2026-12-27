package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.evaluation.QuestionEvaluation.AnswerOutcome;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ReportWriter writer = new ReportWriter();

    @Test
    void jsonContainsRunsQuestionsAggregatesAndCategorySplits() throws IOException {
        EvaluationReport report = report();

        JsonNode root = MAPPER.readTree(writer.toJson(report));

        assertThat(root.get("runs")).hasSize(3);
        JsonNode hybrid = root.get("runs").get(0);
        assertThat(hybrid.get("name").asText()).isEqualTo("hybrid");
        assertThat(hybrid.get("results")).hasSize(2);
        assertThat(hybrid.get("overall").get("questionCount").asInt()).isEqualTo(2);
        assertThat(hybrid.get("overall").get("retrievalScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("ndcgScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("annRecallScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("citationScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("answerCorrectnessScoredCount").asInt())
                .isEqualTo(1);
        assertThat(hybrid.get("overall").get("faithfulnessScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("abstentionScoredCount").asInt()).isEqualTo(2);
        assertThat(hybrid.get("overall").get("recallAt10").asDouble())
                .isCloseTo(1.0, within(1e-12));
        assertThat(hybrid.get("overall").get("annRecallAt10").asDouble())
                .isCloseTo(1.0, within(1e-12));
        assertThat(hybrid.get("overall").get("answerCorrectness").asDouble())
                .isCloseTo(0.9, within(1e-12));
        assertThat(hybrid.get("overall").get("faithfulness").asDouble())
                .isCloseTo(0.8, within(1e-12));
        assertThat(hybrid.get("byCategory").get("factoid").get("questionCount").asInt())
                .isEqualTo(1);
        assertThat(hybrid.get("byCategory").get("multi-hop").get("abstentionAccuracy").asDouble())
                .isCloseTo(1.0, within(1e-12));
        JsonNode firstResult = hybrid.get("results").get(0);
        assertThat(firstResult.get("abstentionCorrect").asBoolean()).isTrue();
        assertThat(firstResult.get("exactChunkIds").get(0).asText()).isEqualTo("e1");
        assertThat(firstResult.get("annRecallAt10").asDouble()).isCloseTo(1.0, within(1e-12));
        assertThat(firstResult.get("answerCorrectness").asDouble())
                .isCloseTo(0.9, within(1e-12));
        assertThat(firstResult.get("faithfulness").asDouble()).isCloseTo(0.8, within(1e-12));
    }

    @Test
    void retrievalOnlyRunHasNullAnswerStageMetricsInJson() throws IOException {
        JsonNode retrievalOnly = MAPPER.readTree(writer.toJson(report())).get("runs").get(2);

        assertThat(retrievalOnly.get("name").asText()).isEqualTo("retrieval-only");
        assertThat(retrievalOnly.get("overall").get("abstentionScoredCount").asInt()).isZero();
        assertThat(retrievalOnly.get("overall").get("abstentionAccuracy").isNull()).isTrue();
        assertThat(retrievalOnly.get("overall").get("citationAccuracy").isNull()).isTrue();
        assertThat(retrievalOnly.get("overall").get("answerCorrectness").isNull()).isTrue();
        assertThat(retrievalOnly.get("overall").get("faithfulness").isNull()).isTrue();
        assertThat(retrievalOnly.get("overall").get("annRecallAt10").asDouble())
                .isCloseTo(1.0, within(1e-12));
        assertThat(retrievalOnly.get("results").get(0).get("outcome").isNull()).isTrue();
        assertThat(retrievalOnly.get("results").get(0).get("abstentionCorrect").isNull())
                .isTrue();
    }

    @Test
    void jsonRoundTripsBackToTheReportModel() throws IOException {
        EvaluationReport report = report();

        EvaluationReport roundTripped = MAPPER.readValue(writer.toJson(report), EvaluationReport.class);

        assertThat(roundTripped).isEqualTo(report);
    }

    @Test
    void jsonIsDeterministicAndEndsWithNewline() {
        EvaluationReport report = report();

        String first = writer.toJson(report);
        String second = writer.toJson(report);

        assertThat(first).isEqualTo(second);
        assertThat(first).endsWith("\n");
    }

    @Test
    void markdownHasOverallComparisonAndPerCategoryTables() {
        String markdown = writer.toMarkdown(report());

        assertThat(markdown).startsWith("# Evaluation report\n\n## Overall comparison\n");
        assertThat(markdown).contains("| Run | Questions | Recall@10 | nDCG@10 | ANN recall@10 |");
        assertThat(markdown).contains(
                "| hybrid | 2 | 1.0000 (n=1) | 1.0000 (n=1) | 1.0000 (n=1) | 1.0000 (n=1) |"
                        + " 0.9000 (n=1) | 0.8000 (n=1) | 1.0000 (n=2) | 100 | 200 | 0.010000 |");
        assertThat(markdown).contains("## hybrid by category");
        assertThat(markdown).contains("| Category | Questions | Recall@10 | nDCG@10 |");
        assertThat(markdown).contains(
                "| factoid | 1 | 1.0000 (n=1) | 1.0000 (n=1) | 1.0000 (n=1) | 1.0000 (n=1) |"
                        + " 0.9000 (n=1) | 0.8000 (n=1) | 1.0000 (n=1) | 100 | 100 | 0.010000 |");
        assertThat(markdown).contains(
                "| multi-hop | 1 | N/A (n=0) | N/A (n=0) | N/A (n=0) | N/A (n=0) |"
                        + " N/A (n=0) | N/A (n=0) | 1.0000 (n=1) | 200 | 200 | 0.000000 |");
    }

    @Test
    void markdownRendersRetrievalOnlyMetricsAsNaWithZeroApplicability() {
        String markdown = writer.toMarkdown(report());

        assertThat(markdown).contains(
                "| retrieval-only | 1 | 1.0000 (n=1) | 1.0000 (n=1) | 1.0000 (n=1) |"
                        + " N/A (n=0) | N/A (n=0) | N/A (n=0) | N/A (n=0) | 50 | 50 | 0.000000 |");
    }

    @Test
    void markdownEscapesPipesAndHandlesEmptyReport() {
        EvaluationReport report = new EvaluationReport(List.of(
                new EvaluationRun("dense|old", List.of())));

        String markdown = writer.toMarkdown(report);

        assertThat(markdown).contains("| dense\\|old | 0 |");
        assertThat(markdown).contains("## dense\\|old by category");
        assertThat(markdown).contains("No questions.");
        assertThat(writer.toMarkdown(new EvaluationReport(List.of())))
                .contains("No evaluation runs.");
    }

    @Test
    void writesDeterministicJsonAndMarkdownFiles(@TempDir Path tempDir) throws IOException {
        EvaluationReport report = report();
        Path json = tempDir.resolve("report.json");
        Path markdown = tempDir.resolve("report.md");

        writer.writeJson(report, json);
        writer.writeMarkdown(report, markdown);

        assertThat(Files.readString(json)).isEqualTo(writer.toJson(report));
        assertThat(Files.readString(markdown)).isEqualTo(writer.toMarkdown(report));
    }

    private static EvaluationReport report() {
        EvaluationRun hybrid = new EvaluationRun("hybrid", List.of(
                new QuestionEvaluation(
                        "question", "factoid", true, AnswerOutcome.ANSWERED, "answer",
                        List.of("g1"), List.of("g1"), 1.0, 1.0,
                        List.of("e1"), 1.0,
                        List.of("g1"), 1.0, 0.9, 0.8,
                        100, "model", 0, 0, 0.01, List.of(), null),
                new QuestionEvaluation(
                        "question", "multi-hop", false, AnswerOutcome.ABSTAINED, null,
                        List.of(), List.of(), null, null,
                        List.of(), null,
                        List.of(), null, null, null,
                        200, "model", 0, 0, 0.0, List.of(), null)));
        EvaluationRun dense = new EvaluationRun("dense|old", List.of(
                new QuestionEvaluation(
                        "question", "factoid", true, AnswerOutcome.ABSTAINED, null,
                        List.of("x"), List.of("g1"), 0.0, 0.0,
                        List.of("e1"), 0.5,
                        List.of(), null, null, null,
                        150, "model", 0, 0, 0.0, List.of("rerank"), null)));
        EvaluationRun retrievalOnly = new EvaluationRun("retrieval-only", List.of(
                new QuestionEvaluation(
                        "question", "factoid", true, null, null,
                        List.of("g1"), List.of("g1"), 1.0, 1.0,
                        List.of("e1"), 1.0,
                        List.of(), null, null, null,
                        50, null, 0, 0, 0.0, List.of(), null)));
        return EvaluationReport.of(hybrid, dense, retrievalOnly);
    }
}