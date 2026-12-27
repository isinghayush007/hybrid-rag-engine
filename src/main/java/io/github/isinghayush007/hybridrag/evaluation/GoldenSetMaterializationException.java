package io.github.isinghayush007.hybridrag.evaluation;

/** A corpus verification or evidence-anchor resolution failure during materialization. */
public class GoldenSetMaterializationException extends RuntimeException {

    public GoldenSetMaterializationException(String message) {
        super(message);
    }
}