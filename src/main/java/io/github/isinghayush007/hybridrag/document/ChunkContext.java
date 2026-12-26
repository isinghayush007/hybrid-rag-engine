package io.github.isinghayush007.hybridrag.document;

public record ChunkContext(
        String documentId,
        String versionId,
        String sourceUri,
        String indexConfigHash) {
}
