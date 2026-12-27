package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Writes an {@link EvaluationReport} as deterministic, machine-readable JSON and as a Markdown
 * report whose overall table compares runs and whose category tables split each run's aggregate
 * metrics by golden-set category. Metric cells include their applicability count and render
 * {@code N/A (n=0)} when a metric has no applicable questions.
 */
@Component
public final class ReportWriter {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final String TABLE_HEADER = """
            | Run | Questions | Recall@10 | nDCG@10 | ANN recall@10 | Citation accuracy | Answer correctness | Faithfulness | Abstention accuracy | p50 latency (ms) | p95 latency (ms) | Est. cost (USD) |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |""";
    private static final String CATEGORY_HEADER = """
            | Category | Questions | Recall@10 | nDCG@10 | ANN recall@10 | Citation accuracy | Answer correctness | Faithfulness | Abstention accuracy | p50 latency (ms) | p95 latency (ms) | Est. cost (USD) |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |""";

    public String toJson(EvaluationReport report) {
        if (report == null) {
            throw new IllegalArgumentException("report must not be null");
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n";
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize evaluation report", error);
        }
    }

    public String toMarkdown(EvaluationReport report) {
        if (report == null) {
            throw new IllegalArgumentException("report must not be null");
        }
        StringBuilder markdown = new StringBuilder("# Evaluation report\n\n## Overall comparison\n\n");
        if (report.runs().isEmpty()) {
            markdown.append("No evaluation runs.\n");
            return markdown.toString();
        }
        markdown.append(TABLE_HEADER).append('\n');
        for (EvaluationRun run : report.runs()) {
            markdown.append(row(run.name(), run.overall())).append('\n');
        }
        for (EvaluationRun run : report.runs()) {
            markdown.append("\n## ").append(escape(run.name())).append(" by category\n\n");
            if (run.byCategory().isEmpty()) {
                markdown.append("No questions.\n");
                continue;
            }
            markdown.append(CATEGORY_HEADER).append('\n');
            for (Map.Entry<String, AggregateMetrics> entry : run.byCategory().entrySet()) {
                markdown.append(row(entry.getKey(), entry.getValue())).append('\n');
            }
        }
        appendMetadata(markdown, report.metadata());
        return markdown.toString();
    }

    private static void appendMetadata(StringBuilder markdown, Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return;
        }
        markdown.append("\n## Run metadata\n\n");
        for (Map.Entry<String, Object> entry : new java.util.TreeMap<>(metadata).entrySet()) {
            markdown.append("- **").append(escape(entry.getKey())).append("**: ");
            markdown.append(escape(String.valueOf(entry.getValue()))).append('\n');
        }
    }

    public void writeJson(EvaluationReport report, Path path) throws IOException {
        Files.writeString(path, toJson(report), StandardCharsets.UTF_8);
    }

    public void writeMarkdown(EvaluationReport report, Path path) throws IOException {
        Files.writeString(path, toMarkdown(report), StandardCharsets.UTF_8);
    }

    private static String row(String label, AggregateMetrics metrics) {
        return "| " + escape(label)
                + " | " + metrics.questionCount()
                + " | " + metric(metrics.recallAt10(), metrics.retrievalScoredCount())
                + " | " + metric(metrics.ndcgAt10(), metrics.ndcgScoredCount())
                + " | " + metric(metrics.annRecallAt10(), metrics.annRecallScoredCount())
                + " | " + metric(metrics.citationAccuracy(), metrics.citationScoredCount())
                + " | " + metric(metrics.answerCorrectness(), metrics.answerCorrectnessScoredCount())
                + " | " + metric(metrics.faithfulness(), metrics.faithfulnessScoredCount())
                + " | " + metric(metrics.abstentionAccuracy(), metrics.abstentionScoredCount())
                + " | " + metrics.p50LatencyMs()
                + " | " + metrics.p95LatencyMs()
                + " | " + cost(metrics.estimatedCostUsd())
                + " |";
    }

    private static String metric(Double value, int applicableCount) {
        String rendered = value == null
                ? "N/A"
                : String.format(Locale.ROOT, "%.4f", value);
        return rendered + " (n=" + applicableCount + ")";
    }

    private static String cost(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static String escape(String value) {
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}