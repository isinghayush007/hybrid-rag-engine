package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A deterministic, serializable collection of named evaluation runs plus run-level metadata
 * (dataset/config/model/prompt hashes and retrieval-depth semantics).
 */
public record EvaluationReport(List<EvaluationRun> runs, Map<String, Object> metadata) {

    public EvaluationReport {
        runs = runs == null ? List.of() : List.copyOf(runs);
        metadata = metadata == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    public EvaluationReport(List<EvaluationRun> runs) {
        this(runs, Map.of());
    }

    public static EvaluationReport of(EvaluationRun... runs) {
        return new EvaluationReport(runs == null ? List.of() : List.of(runs), Map.of());
    }

    public EvaluationReport withMetadata(Map<String, Object> metadata) {
        return new EvaluationReport(runs, metadata);
    }
}