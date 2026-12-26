package io.github.isinghayush007.hybridrag.index.qdrant;

/** A dense-search hit: the matched chunk identity and its similarity score. */
public record ChunkHit(
        String chunkId,
        String documentId,
        String versionId,
        String text,
        float score) {
}