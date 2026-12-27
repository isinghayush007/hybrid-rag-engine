package io.github.isinghayush007.hybridrag.evaluation;

/** A golden-set distribution, pairing, or provenance validation failure. */
public class GoldenSetValidationException extends RuntimeException {

    public GoldenSetValidationException(String message) {
        super(message);
    }
}