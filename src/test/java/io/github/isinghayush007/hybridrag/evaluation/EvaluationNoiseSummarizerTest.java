package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;

class EvaluationNoiseSummarizerTest {

    @Test
    void summarizesMeanMinMaxAndPopulationStddevOverallAndByCategory() {
        EvaluationReport first = report(0.5, 10);
        EvaluationReport second = report(1.0, 30);

        EvaluationNoiseSummary summary = EvaluationNoiseSummarizer.summarize(
                List.of(first, second), java.util.Map.of("datasetVersion", "test"));
        EvaluationNoiseSummary.MetricNoise recall =
                summary.runs().getFirst().overall().get("recallAt10");

        assertThat(summary.repeatCount()).isEqualTo(2);
        assertThat(recall.samples()).isEqualTo(2);
        assertThat(recall.mean()).isCloseTo(0.75, within(1e-12));
        assertThat(recall.min()).isEqualTo(0.5);
        assertThat(recall.max()).isEqualTo(1.0);
        assertThat(recall.stddev()).isCloseTo(0.25, within(1e-12));
        EvaluationNoiseSummary.MetricNoise latency =
                summary.runs().getFirst().overall().get("p50LatencyMs");
        assertThat(latency.mean()).isEqualTo(20.0);
        assertThat(latency.min()).isEqualTo(10.0);
        assertThat(latency.max()).isEqualTo(30.0);
        assertThat(summary.runs().getFirst().byCategory().get("factoid").get("recallAt10"))
                .isEqualTo(recall);
        assertThat(EvaluationNoiseSummarizer.toJson(summary))
                .contains("\"recallAt10\"")
                .contains("\"stddev\"");
        assertThat(EvaluationNoiseSummarizer.toMarkdown(summary))
                .contains("# Evaluation noise summary")
                .contains("| recallAt10 | 2 |")
                .contains("## Metadata")
                .contains("datasetVersion")
                .contains("test");
    }

    private static EvaluationReport report(double recall, long latencyMs) {
        QuestionEvaluation row = new QuestionEvaluation(
                "question", "factoid", true, null, null,
                List.of("c1"), List.of("c1"), recall, recall,
                List.of("e1"), 1.0,
                List.of(), null, null, null,
                latencyMs, null, 0, 0, 0.0, List.of(), null);
        return new EvaluationReport(List.of(new EvaluationRun("bm25-only", List.of(row))));
    }
}