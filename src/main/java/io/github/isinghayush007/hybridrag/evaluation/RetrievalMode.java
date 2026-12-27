package io.github.isinghayush007.hybridrag.evaluation;

/** Retrieval configurations compared by the evaluation harness. */
public enum RetrievalMode {
    FIXED_SIZE_BASELINE("fixed-size-baseline"),
    BM25_ONLY("bm25-only"),
    DENSE_ONLY("dense-only"),
    HYBRID_RRF("hybrid-rrf"),
    HYBRID_RRF_RERANK("hybrid-rrf-rerank");

    private final String id;

    RetrievalMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    @Override
    public String toString() {
        return id;
    }
}