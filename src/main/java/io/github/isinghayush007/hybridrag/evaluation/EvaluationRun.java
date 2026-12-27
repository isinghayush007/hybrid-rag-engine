package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One named evaluation run (for example a retrieval mode) with its per-question results and
 * aggregate views. The two-argument constructor computes both aggregates from the results.
 */
public record EvaluationRun(
        String name,
        List<QuestionEvaluation> results,
        AggregateMetrics overall,
        Map<String, AggregateMetrics> byCategory) {

    public EvaluationRun {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        name = name.trim();
        results = results == null ? List.of() : List.copyOf(results);
        overall = overall == null ? Metrics.aggregate(results) : overall;
        byCategory = byCategory == null
                ? Metrics.aggregateByCategory(results)
                : Collections.unmodifiableMap(new TreeMap<>(byCategory));
    }

    public EvaluationRun(String name, List<QuestionEvaluation> results) {
        this(name, results, null, null);
    }
}