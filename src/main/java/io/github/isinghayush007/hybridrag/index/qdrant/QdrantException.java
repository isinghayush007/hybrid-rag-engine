package io.github.isinghayush007.hybridrag.index.qdrant;

import org.springframework.http.HttpStatusCode;

/** A Qdrant HTTP failure. Carries the status only; response bodies are never captured. */
public class QdrantException extends RuntimeException {

    private final HttpStatusCode statusCode;

    public QdrantException(HttpStatusCode statusCode) {
        super("Qdrant request failed with HTTP status " + statusCode.value());
        this.statusCode = statusCode;
    }

    public HttpStatusCode statusCode() {
        return statusCode;
    }
}