package io.github.isinghayush007.hybridrag.evaluation;

/** Operational judge failure: the judge did not return the strict JSON it was asked for. */
public class EvaluationJudgeException extends RuntimeException {

    public EvaluationJudgeException(String message) {
        super(message);
    }

    public EvaluationJudgeException(String message, Throwable cause) {
        super(message, cause);
    }
}