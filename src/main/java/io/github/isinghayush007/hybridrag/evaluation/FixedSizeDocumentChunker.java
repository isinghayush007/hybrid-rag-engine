package io.github.isinghayush007.hybridrag.evaluation;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import io.github.isinghayush007.hybridrag.document.ChunkContext;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentChunkSpan;
import io.github.isinghayush007.hybridrag.document.DocumentIdentity;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.ParsedDocument;
import io.github.isinghayush007.hybridrag.document.TokenWindowSplitter;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Evaluation-only fixed-size chunker used to build the isolated baseline index.
 *
 * <p>It deliberately ignores headings and page boundaries and reuses the production token-window
 * splitter. Nothing in production ingestion constructs this class.
 */
public final class FixedSizeDocumentChunker {

    public static final String STRATEGY = "fixed-size-token-window-v1";

    private final Encoding encoding;
    private final ChunkingConfig config;
    private final Clock clock;

    public FixedSizeDocumentChunker(int maxTokens, int overlapTokens) {
        this(new ChunkingConfig(maxTokens, overlapTokens), Clock.systemUTC());
    }

    public FixedSizeDocumentChunker(int maxTokens, int overlapTokens, Clock clock) {
        this(new ChunkingConfig(maxTokens, overlapTokens), clock);
    }

    public FixedSizeDocumentChunker(ChunkingConfig config) {
        this(config, Clock.systemUTC());
    }

    public FixedSizeDocumentChunker(ChunkingConfig config, Clock clock) {
        this.encoding = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);
        this.config = config;
        this.clock = clock;
    }

    public List<DocumentChunk> chunk(ParsedDocument document, ChunkContext context) {
        return chunkSpans(document, context).stream()
                .map(DocumentChunkSpan::chunk)
                .toList();
    }

    public List<DocumentChunk> chunk(String text, ChunkContext context) {
        return chunkSpans(text, context).stream()
                .map(DocumentChunkSpan::chunk)
                .toList();
    }

    public List<DocumentChunkSpan> chunkSpans(ParsedDocument document, ChunkContext context) {
        String text = document.sections().stream()
                .map(ParsedDocument.Section::text)
                .filter(section -> section != null && !section.isBlank())
                .map(String::strip)
                .collect(Collectors.joining("\n\n"));
        return chunkSpans(text, context);
    }

    public List<DocumentChunkSpan> chunkSpans(String text, ChunkContext context) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        TokenWindowSplitter splitter =
                new TokenWindowSplitter(encoding, config.maxTokens(), config.overlapTokens());
        Instant createdAt = clock.instant();
        List<DocumentChunkSpan> spans = new ArrayList<>();
        int chunkIndex = 0;
        for (TokenWindowSplitter.ChunkSpan window : splitter.splitSpans(text)) {
            String windowText = window.text();
            String contentHash = Hashing.sha256(windowText);
            String idSource = context.documentId() + "|" + context.versionId() + "|"
                    + STRATEGY + "|" + chunkIndex + "|" + contentHash;
            spans.add(new DocumentChunkSpan(
                    new DocumentChunk(
                            DocumentIdentity.stableId(idSource),
                            context.documentId(),
                            context.versionId(),
                            chunkIndex,
                            context.sourceUri(),
                            List.of(),
                            null,
                            windowText,
                            encoding.countTokensOrdinary(windowText),
                            contentHash,
                            context.indexConfigHash(),
                            DocumentParserRegistry.PARSER_VERSION,
                            STRATEGY,
                            createdAt),
                    window.start(),
                    window.end()));
            chunkIndex++;
        }
        return List.copyOf(spans);
    }
}