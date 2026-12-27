package io.github.isinghayush007.hybridrag.evaluation;

/** Fatal evaluation setup failure; the process exits nonzero without writing a report. */
public class EvaluationSetupException extends RuntimeException {

    public EvaluationSetupException(String message) {
        super(message);
    }

    public EvaluationSetupException(String message, Throwable cause) {
        super(message, cause);
    }
}