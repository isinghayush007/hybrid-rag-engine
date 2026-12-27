package io.github.isinghayush007.hybridrag.index.lucene;

import java.util.List;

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