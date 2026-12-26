package io.github.isinghayush007.hybridrag.diagnostics;

public final class ErrorSanitizer {

    private static final int MAX_LENGTH = 500;

    private ErrorSanitizer() {
    }

    public static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String normalized = message.replaceAll("[\\r\\n\\t]", " ");
        String redacted = normalized
                .replaceAll("(?i)bearer\\s+\\S+", "Bearer REDACTED")
                .replaceAll("(?i)(api[_-]?key|token|secret)=\\S+", "$1=REDACTED")
                .replaceAll("[^a-zA-Z0-9:_\\-,. =]", "")
                .replaceAll("\\s+", " ")
                .trim();
        return redacted.length() <= MAX_LENGTH ? redacted : redacted.substring(0, MAX_LENGTH);
    }

    public static String rootCauseMessage(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return sanitize(root.getClass().getSimpleName() + (message == null ? "" : ": " + message));
    }
}
