package io.github.isinghayush007.hybridrag.retrieval;

public record RetrievedChunk(
        String chunkId,
        String documentId,
        String versionId,
        String text,
        double score) {

    RetrievedChunk withScore(double newScore) {
        return new RetrievedChunk(chunkId, documentId, versionId, text, newScore);
    }
}