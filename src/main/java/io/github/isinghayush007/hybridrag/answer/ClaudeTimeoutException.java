package io.github.isinghayush007.hybridrag.answer;

/** A Claude transport timeout, kept distinct so the API layer can map it to HTTP 504. */
public class ClaudeTimeoutException extends ClaudeAnswerException {

    public ClaudeTimeoutException() {
        super("Claude request timed out");
    }
}