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

        assertThat(root.get("runs")).hasSize(2);
        JsonNode hybrid = root.get("runs").get(0);
        assertThat(hybrid.get("name").asText()).isEqualTo("hybrid");
        assertThat(hybrid.get("results")).hasSize(2);
        assertThat(hybrid.get("overall").get("questionCount").asInt()).isEqualTo(2);
        assertThat(hybrid.get("overall").get("retrievalScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("citationScoredCount").asInt()).isEqualTo(1);
        assertThat(hybrid.get("overall").get("recallAt10").asDouble())
                .isCloseTo(1.0, within(1e-12));
        assertThat(hybrid.get("byCategory").get("factoid").get("questionCount").asInt())
                .isEqualTo(1);
        assertThat(hybrid.get("byCategory").get("multi-hop").get("abstentionAccuracy").asDouble())
                .isCloseTo(1.0, within(1e-12));
        assertThat(hybrid.get("results").get(0).get("abstentionCorrect").asBoolean())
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
        assertThat(markdown).contains("| Run | Questions | Recall@10 | nDCG@10 |");
        assertThat(markdown).contains(
                "| hybrid | 2 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 100 | 200 | 0.010000 |");
        assertThat(markdown).contains("## hybrid by category");
        assertThat(markdown).contains("| Category | Questions | Recall@10 | nDCG@10 |");
        assertThat(markdown).contains(
                "| factoid | 1 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 100 | 100 | 0.010000 |");
        assertThat(markdown).contains(
                "| multi-hop | 1 | 0.0000 | 0.0000 | 0.0000 | 1.0000 | 200 | 200 | 0.000000 |");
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
                result("factoid", true, AnswerOutcome.ANSWERED, List.of("g1"),
                        1.0, 1.0, List.of("g1"), 1.0, 100, 0.01, List.of()),
                result("multi-hop", false, AnswerOutcome.ABSTAINED, List.of(),
                        null, null, List.of(), null, 200, 0.0, List.of())));
        EvaluationRun dense = new EvaluationRun("dense|old", List.of(
                result("factoid", true, AnswerOutcome.ABSTAINED, List.of("g1"),
                        0.0, 0.0, List.of(), null, 150, 0.0, List.of("rerank"))));
        return EvaluationReport.of(hybrid, dense);
    }

    private static QuestionEvaluation result(
            String category,
            boolean answerable,
            AnswerOutcome outcome,
            List<String> gold,
            Double recall,
            Double ndcg,
            List<String> cited,
            Double citationAccuracy,
            long latencyMs,
            double cost,
            List<String> degraded) {
        return new QuestionEvaluation(
                "question",
                category,
                answerable,
                outcome,
                null,
                List.of(),
                gold,
                recall,
                ndcg,
                cited,
                citationAccuracy,
                latencyMs,
                "model",
                0,
                0,
                cost,
                degraded,
                null);
    }
}