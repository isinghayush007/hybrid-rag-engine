package io.github.isinghayush007.hybridrag.answer;

/** A Claude HTTP failure. Carries the status only; response bodies are never captured. */
public class ClaudeProviderException extends ClaudeAnswerException {

    private final int statusCode;

    public ClaudeProviderException(int statusCode) {
        super("Claude request failed with HTTP " + statusCode);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}