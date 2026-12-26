package io.github.isinghayush007.hybridrag.document;

import java.time.Instant;

public final class DocumentModels {

    private DocumentModels() {
    }

    public record DocumentRecord(
            String documentId,
            String sourceUri,
            String sourceName,
            String contentSha256,
            String activeVersionId,
            String status,
            Integer chunkCount,
            String indexConfigHash,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record VersionRecord(
            String versionId,
            String documentId,
            String contentSha256,
            String status,
            Integer chunkCount,
            String errorCode,
            String errorMessage,
            String indexConfigHash,
            Instant createdAt,
            Instant readyAt) {
    }

    public record IndexManifest(
            String indexConfigHash,
            String parserVersion,
            String chunkingStrategy,
            int maxTokens,
            int overlapTokens,
            String embeddingModel,
            int embeddingDimension,
            String qdrantCollection) {
    }
}