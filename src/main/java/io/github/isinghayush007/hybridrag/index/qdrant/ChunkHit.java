package io.github.isinghayush007.hybridrag.index.qdrant;

import java.util.List;

/** A dense-search hit: the matched chunk identity and its similarity score. */
public record ChunkHit(
        String chunkId,
        String documentId,
        String versionId,
        String text,
        float score,
        String sourceUri,
        List<String> headingPath,
        Integer pageNumber) {

    public ChunkHit {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }
}