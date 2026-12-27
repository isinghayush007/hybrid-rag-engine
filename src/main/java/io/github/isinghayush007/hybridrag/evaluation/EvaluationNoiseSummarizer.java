package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Aggregates repeated reports into mean/min/max/stddev noise statistics. */
public final class EvaluationNoiseSummarizer {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final List<String> METRICS = List.of(
            "recallAt10",
            "ndcgAt10",
            "annRecallAt10",
            "citationAccuracy",
            "answerCorrectness",
            "faithfulness",
            "abstentionAccuracy",
            "p50LatencyMs",
            "p95LatencyMs",
            "estimatedCostUsd",
            "degradedQuestionCount");

    private EvaluationNoiseSummarizer() {
    }

    public static EvaluationNoiseSummary summarize(
            List<EvaluationReport> reports, Map<String, Object> metadata) {
        if (reports == null || reports.isEmpty()) {
            throw new IllegalArgumentException("At least one report is required");
        }
        Map<String, List<EvaluationRun>> runsByName = new LinkedHashMap<>();
        for (EvaluationReport report : reports) {
            for (EvaluationRun run : report.runs()) {
                runsByName.computeIfAbsent(run.name(), ignored -> new ArrayList<>()).add(run);
            }
        }
        List<EvaluationNoiseSummary.RunNoise> runs = new ArrayList<>();
        for (Map.Entry<String, List<EvaluationRun>> entry : runsByName.entrySet()) {
            runs.add(new EvaluationNoiseSummary.RunNoise(
                    entry.getKey(),
                    metricNoise(entry.getValue().stream().map(EvaluationRun::overall).toList()),
                    categoryNoise(entry.getValue())));
        }
        return new EvaluationNoiseSummary(reports.size(), runs, metadata);
    }

    public static String toJson(EvaluationNoiseSummary summary) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(summary) + "\n";
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize evaluation noise summary", error);
        }
    }

    public static String toMarkdown(EvaluationNoiseSummary summary) {
        StringBuilder markdown = new StringBuilder("# Evaluation noise summary\n\n");
        markdown.append("Repeats: ").append(summary.repeatCount()).append("\n");
        for (EvaluationNoiseSummary.RunNoise run : summary.runs()) {
            markdown.append("\n## ").append(escape(run.run())).append(" overall\n\n");
            markdown.append(metricTable(run.overall()));
            for (Map.Entry<String, Map<String, EvaluationNoiseSummary.MetricNoise>> category
                    : run.byCategory().entrySet()) {
                markdown.append("\n### ").append(escape(run.run())).append(" / ")
                        .append(escape(category.getKey())).append("\n\n");
                markdown.append(metricTable(category.getValue()));
            }
        }
        if (!summary.metadata().isEmpty()) {
            markdown.append("\n## Metadata\n\n");
            for (Map.Entry<String, Object> entry
                    : new TreeMap<>(summary.metadata()).entrySet()) {
                markdown.append("- **").append(escape(entry.getKey())).append("**: ")
                        .append(escape(String.valueOf(entry.getValue()))).append('\n');
            }
        }
        return markdown.toString();
    }

    private static String metricTable(Map<String, EvaluationNoiseSummary.MetricNoise> metrics) {
        StringBuilder table = new StringBuilder(
                "| Metric | Samples | Mean | Min | Max | Stddev |\n"
                        + "| --- | ---: | ---: | ---: | ---: | ---: |\n");
        for (String metric : METRICS) {
            EvaluationNoiseSummary.MetricNoise noise = metrics.get(metric);
            if (noise == null) {
                continue;
            }
            table.append("| ").append(metric)
                    .append(" | ").append(noise.samples())
                    .append(" | ").append(format(noise.mean()))
                    .append(" | ").append(format(noise.min()))
                    .append(" | ").append(format(noise.max()))
                    .append(" | ").append(format(noise.stddev()))
                    .append(" |\n");
        }
        return table.toString();
    }

    private static Map<String, EvaluationNoiseSummary.MetricNoise> metricNoise(
            List<AggregateMetrics> aggregates) {
        Map<String, EvaluationNoiseSummary.MetricNoise> metrics = new LinkedHashMap<>();
        for (String metric : METRICS) {
            List<Double> values = new ArrayList<>();
            for (AggregateMetrics aggregate : aggregates) {
                Double value = value(aggregate, metric);
                if (value != null) {
                    values.add(value);
                }
            }
            metrics.put(metric, statistics(values));
        }
        return metrics;
    }

    private static Map<String, Map<String, EvaluationNoiseSummary.MetricNoise>> categoryNoise(
            List<EvaluationRun> runs) {
        Map<String, List<AggregateMetrics>> byCategory = new TreeMap<>();
        for (EvaluationRun run : runs) {
            run.byCategory().forEach((category, aggregate) ->
                    byCategory.computeIfAbsent(category, ignored -> new ArrayList<>())
                            .add(aggregate));
        }
        Map<String, Map<String, EvaluationNoiseSummary.MetricNoise>> result = new LinkedHashMap<>();
        byCategory.forEach((category, aggregates) ->
                result.put(category, metricNoise(aggregates)));
        return result;
    }

    private static Double value(AggregateMetrics aggregate, String metric) {
        return switch (metric) {
            case "recallAt10" -> aggregate.recallAt10();
            case "ndcgAt10" -> aggregate.ndcgAt10();
            case "annRecallAt10" -> aggregate.annRecallAt10();
            case "citationAccuracy" -> aggregate.citationAccuracy();
            case "answerCorrectness" -> aggregate.answerCorrectness();
            case "faithfulness" -> aggregate.faithfulness();
            case "abstentionAccuracy" -> aggregate.abstentionAccuracy();
            case "p50LatencyMs" -> (double) aggregate.p50LatencyMs();
            case "p95LatencyMs" -> (double) aggregate.p95LatencyMs();
            case "estimatedCostUsd" -> aggregate.estimatedCostUsd();
            case "degradedQuestionCount" -> (double) aggregate.degradedQuestionCount();
            default -> throw new IllegalArgumentException("Unknown metric " + metric);
        };
    }

    private static EvaluationNoiseSummary.MetricNoise statistics(List<Double> values) {
        if (values.isEmpty()) {
            return new EvaluationNoiseSummary.MetricNoise(0, null, null, null, null);
        }
        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double min = values.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
        double max = values.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
        double variance = values.stream()
                .mapToDouble(value -> (value - mean) * (value - mean))
                .average()
                .orElse(0.0);
        return new EvaluationNoiseSummary.MetricNoise(
                values.size(), mean, min, max, Math.sqrt(variance));
    }

    private static String format(Double value) {
        return value == null ? "N/A" : String.format(Locale.ROOT, "%.6f", value);
    }

    private static String escape(String value) {
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}