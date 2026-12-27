package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IndexManifest;
import org.springframework.stereotype.Component;

@Component
public class IndexConfig {

    private final IndexManifest manifest;
    private final String hash;

    public IndexConfig(RagProperties properties) {
        String parserVersion = DocumentParserRegistry.PARSER_VERSION;
        String chunkingStrategy = DocumentChunker.STRATEGY;
        int maxTokens = properties.chunking().maxTokens();
        int overlapTokens = properties.chunking().overlapTokens();
        String embeddingModel = properties.embedding().model();
        int embeddingDimension = properties.embedding().dimensions();
        String qdrantCollection = properties.qdrant().collection();
        this.hash = hashFor(properties, chunkingStrategy);
        this.manifest = new IndexManifest(
                hash,
                parserVersion,
                chunkingStrategy,
                maxTokens,
                overlapTokens,
                embeddingModel,
                embeddingDimension,
                qdrantCollection);
    }

    /** Same formula as the production index config, for a caller-selected chunking strategy. */
    public static String hashFor(RagProperties properties, String chunkingStrategy) {
        return Hashing.sha256(String.join(
                "|",
                DocumentParserRegistry.PARSER_VERSION,
                chunkingStrategy,
                Integer.toString(properties.chunking().maxTokens()),
                Integer.toString(properties.chunking().overlapTokens()),
                properties.embedding().model(),
                Integer.toString(properties.embedding().dimensions()),
                properties.qdrant().collection()));
    }

    public String hash() {
        return hash;
    }

    public IndexManifest manifest() {
        return manifest;
    }
}