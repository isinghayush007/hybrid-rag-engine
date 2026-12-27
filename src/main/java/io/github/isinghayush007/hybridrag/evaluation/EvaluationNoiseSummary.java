package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Mean/min/max/stddev of the main metrics across repeated evaluation runs. */
public record EvaluationNoiseSummary(
        int repeatCount,
        List<RunNoise> runs,
        Map<String, Object> metadata) {

    public EvaluationNoiseSummary {
        runs = runs == null ? List.of() : List.copyOf(runs);
        metadata = copy(metadata);
    }

    public record RunNoise(
            String run,
            Map<String, MetricNoise> overall,
            Map<String, Map<String, MetricNoise>> byCategory) {

        public RunNoise {
            overall = copy(overall);
            byCategory = copy(byCategory);
        }
    }

    private static <K, V> Map<K, V> copy(Map<K, V> source) {
        return source == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    public record MetricNoise(
            int samples,
            Double mean,
            Double min,
            Double max,
            Double stddev) {
    }
}