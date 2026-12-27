package io.github.isinghayush007.hybridrag.retrieval;

import java.util.List;

/** Retrieved chunks plus the retrieval branches that were unavailable for this query. */
public record RetrievalResult(List<RetrievedChunk> chunks, List<String> degraded) {

    public RetrievalResult {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
        degraded = degraded == null ? List.of() : List.copyOf(degraded);
    }
}