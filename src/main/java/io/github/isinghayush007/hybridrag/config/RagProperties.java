package io.github.isinghayush007.hybridrag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rag")
public record RagProperties(
        @DefaultValue Storage storage,
        @DefaultValue Chunking chunking,
        @DefaultValue Embedding embedding,
        @DefaultValue Qdrant qdrant,
        @DefaultValue Upload upload,
        @DefaultValue Ingestion ingestion) {

    public RagProperties {
        if (storage.path() == null || storage.path().isBlank()) {
            throw new IllegalArgumentException("Storage path must not be blank");
        }
        if (chunking.maxTokens() < 1 || chunking.overlapTokens() < 0
                || chunking.overlapTokens() >= chunking.maxTokens()) {
            throw new IllegalArgumentException("Invalid chunking configuration");
        }
        if (embedding.dimensions() < 1) {
            throw new IllegalArgumentException("Embedding dimensions must be positive");
        }
        if (upload.maxBytes() < 1) {
            throw new IllegalArgumentException("Maximum upload size must be positive");
        }
        if (ingestion.maxInFlight() < 1 || ingestion.queueCapacity() < 0) {
            throw new IllegalArgumentException("Invalid ingestion capacity configuration");
        }
    }

    public record Storage(@DefaultValue("./data/documents") String path) {
    }

    public record Chunking(
            @DefaultValue("400") int maxTokens,
            @DefaultValue("60") int overlapTokens) {
    }

    public record Embedding(
            @DefaultValue("text-embedding-3-small") String model,
            @DefaultValue("1536") int dimensions) {
    }

    public record Qdrant(
            @DefaultValue("http://localhost:6333") String url,
            @DefaultValue("document_chunks_v1") String collection) {
    }

    public record Upload(@DefaultValue("26214400") long maxBytes) {
    }

    public record Ingestion(
            @DefaultValue("4") int maxInFlight,
            @DefaultValue("100") int queueCapacity) {
    }
}