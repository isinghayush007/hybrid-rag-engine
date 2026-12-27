package io.github.isinghayush007.hybridrag.answer;

/** Sanitized Claude answer-generation failure safe to surface to callers. */
public class ClaudeAnswerException extends RuntimeException {

    public ClaudeAnswerException(String message) {
        super(message);
    }
}