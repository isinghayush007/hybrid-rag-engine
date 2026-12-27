package io.github.isinghayush007.hybridrag.evaluation;

/**
 * Entry point invoked by {@link EvaluationApplication} when {@code rag.evaluation.enabled=true}.
 *
 * <p>The concrete runner is wired in a later increment; until then an enabled launch logs that no
 * runner is registered and exits cleanly.
 */
@FunctionalInterface
public interface EvaluationRunner {

    void run(EvaluationProperties properties) throws Exception;
}