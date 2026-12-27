package io.github.isinghayush007.hybridrag.evaluation;

/** A JSONL golden-set validation failure, tied to its 1-based physical line. */
public class GoldenSetParseException extends RuntimeException {

    private final int lineNumber;

    public GoldenSetParseException(int lineNumber, String message) {
        super("golden set line " + lineNumber + ": " + message);
        this.lineNumber = lineNumber;
    }

    public int lineNumber() {
        return lineNumber;
    }
}