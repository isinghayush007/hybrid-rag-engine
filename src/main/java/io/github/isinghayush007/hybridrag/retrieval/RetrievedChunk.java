package io.github.isinghayush007.hybridrag.retrieval;

import java.util.List;

public record RetrievedChunk(
        String chunkId,
        String documentId,
        String versionId,
        String text,
        double score,
        String sourceUri,
        List<String> headingPath,
        Integer pageNumber) {

    public RetrievedChunk {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }

    RetrievedChunk withScore(double newScore) {
        return new RetrievedChunk(
                chunkId, documentId, versionId, text, newScore, sourceUri, headingPath, pageNumber);
    }
}