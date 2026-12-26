package io.github.isinghayush007.hybridrag.document;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class DocumentChunker {

    static final String STRATEGY = "heading-aware-token-window-v1";

    private final Encoding encoding;
    private final ChunkingConfig config;
    private final Clock clock;

    public DocumentChunker() {
        this(ChunkingConfig.defaults(), Clock.systemUTC());
    }

    public DocumentChunker(ChunkingConfig config) {
        this(config, Clock.systemUTC());
    }

    DocumentChunker(ChunkingConfig config, Clock clock) {
        this.encoding = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);
        this.config = config;
        this.clock = clock;
    }

    public List<DocumentChunk> chunk(ParsedDocument document, ChunkContext context) {
        TokenWindowSplitter splitter =
                new TokenWindowSplitter(encoding, config.maxTokens(), config.overlapTokens());
        List<DocumentChunk> chunks = new ArrayList<>();
        Instant createdAt = clock.instant();

        for (ParsedDocument.Section section : document.sections()) {
            for (String text : splitter.split(section.text())) {
                int chunkIndex = chunks.size();
                String contentHash = Hashing.sha256(text);
                String idSource = context.documentId() + "|" + context.versionId() + "|"
                        + chunkIndex + "|" + contentHash;
                String chunkId = UUID.nameUUIDFromBytes(idSource.getBytes(StandardCharsets.UTF_8)).toString();

                chunks.add(new DocumentChunk(
                        chunkId,
                        context.documentId(),
                        context.versionId(),
                        chunkIndex,
                        context.sourceUri(),
                        section.headingPath(),
                        section.pageNumber(),
                        text,
                        encoding.countTokensOrdinary(text),
                        contentHash,
                        context.indexConfigHash(),
                        STRATEGY,
                        createdAt));
            }
        }
        return List.copyOf(chunks);
    }
}
