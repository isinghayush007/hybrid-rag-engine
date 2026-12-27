package io.github.isinghayush007.hybridrag.evaluation;

/** A golden-set manifest parse or validation failure. */
public class GoldenSetManifestException extends RuntimeException {

    public GoldenSetManifestException(String message) {
        super(message);
    }
}