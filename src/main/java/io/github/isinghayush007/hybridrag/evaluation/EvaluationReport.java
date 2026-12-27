package io.github.isinghayush007.hybridrag.evaluation;

import java.util.List;

/** A deterministic, serializable collection of named evaluation runs. */
public record EvaluationReport(List<EvaluationRun> runs) {

    public EvaluationReport {
        runs = runs == null ? List.of() : List.copyOf(runs);
    }

    public static EvaluationReport of(EvaluationRun... runs) {
        return new EvaluationReport(runs == null ? List.of() : List.of(runs));
    }
}