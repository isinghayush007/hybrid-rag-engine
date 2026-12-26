package io.github.isinghayush007.hybridrag.document;

public class DocumentTooLargeException extends RuntimeException {

    public DocumentTooLargeException(long maxBytes) {
        super("The upload exceeds the configured limit of " + maxBytes + " bytes");
    }
}