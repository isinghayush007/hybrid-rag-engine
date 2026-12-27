package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Entry point invoked by {@link EvaluationApplication} when {@code rag.evaluation.enabled=true}.
 *
 * <p>{@link DefaultEvaluationRunner} provides the concrete retrieval and answer evaluation
 * pipeline. Tests may register a lightweight implementation to exercise the launcher.
 */
@FunctionalInterface
public interface EvaluationRunner {

    void run(EvaluationProperties properties) throws Exception;
}