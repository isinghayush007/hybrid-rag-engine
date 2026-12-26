package io.github.isinghayush007.hybridrag.index.lucene;

public record ChunkHit(
        String chunkId,
        String documentId,
        String versionId,
        String text,
        float score) {
}