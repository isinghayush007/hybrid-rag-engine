package io.github.isinghayush007.hybridrag.evaluation;

/** A corpus manifest parse or validation failure. */
public class CorpusManifestException extends RuntimeException {

    public CorpusManifestException(String message) {
        super(message);
    }
}