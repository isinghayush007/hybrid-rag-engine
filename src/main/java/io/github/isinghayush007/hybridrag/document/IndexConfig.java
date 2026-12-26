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
        this.hash = Hashing.sha256(String.join("|",
                parserVersion,
                chunkingStrategy,
                Integer.toString(maxTokens),
                Integer.toString(overlapTokens),
                embeddingModel,
                Integer.toString(embeddingDimension),
                qdrantCollection));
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

    public String hash() {
        return hash;
    }

    public IndexManifest manifest() {
        return manifest;
    }
}