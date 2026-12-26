package io.github.isinghayush007.hybridrag.document;

public class IngestionCapacityException extends RuntimeException {

    public IngestionCapacityException() {
        super("Ingestion capacity reached; retry later");
    }
}