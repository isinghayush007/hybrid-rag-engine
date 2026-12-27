package io.github.isinghayush007.hybridrag.retrieval;

/** Both retrieval branches failed, so no grounded context can be produced. */
public class RetrievalUnavailableException extends RuntimeException {

    public RetrievalUnavailableException() {
        super("Dense and sparse retrieval are both unavailable");
    }
}