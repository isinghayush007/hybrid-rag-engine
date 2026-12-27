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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public class DocumentChunker {

    public static final String STRATEGY = "heading-aware-packed-token-window-v2";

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
        return chunkSpans(document, context).stream()
                .map(DocumentChunkSpan::chunk)
                .toList();
    }

    public List<DocumentChunkSpan> chunkSpans(ParsedDocument document, ChunkContext context) {
        return chunkSpans(document, context, 0);
    }

    /**
     * Chunks the document and returns exact spans in each group's text. {@code firstChunkIndex}
     * lets callers split groups across calls while preserving the production chunk IDs.
     */
    public List<DocumentChunkSpan> chunkSpans(
            ParsedDocument document, ChunkContext context, int firstChunkIndex) {
        TokenWindowSplitter splitter =
                new TokenWindowSplitter(encoding, config.maxTokens(), config.overlapTokens());
        List<DocumentChunkSpan> spans = new ArrayList<>();
        List<ParsedDocument.Section> group = new ArrayList<>();
        AtomicReference<GroupKey> groupKey = new AtomicReference<>();
        Instant createdAt = clock.instant();

        document.sections().forEach(section -> {
            GroupKey sectionKey = new GroupKey(section.headingPath(), section.pageNumber());
            if (groupKey.get() != null && !groupKey.get().equals(sectionKey)) {
                appendGroupSpans(
                        spans, group, groupKey.get(), splitter, context, createdAt,
                        firstChunkIndex + spans.size());
                group.clear();
            }
            groupKey.set(sectionKey);
            group.add(section);
        });
        if (groupKey.get() != null) {
            appendGroupSpans(
                    spans, group, groupKey.get(), splitter, context, createdAt,
                    firstChunkIndex + spans.size());
        }
        return List.copyOf(spans);
    }

    private void appendGroupSpans(
            List<DocumentChunkSpan> spans,
            List<ParsedDocument.Section> sections,
            GroupKey groupKey,
            TokenWindowSplitter splitter,
            ChunkContext context,
            Instant createdAt,
            int firstChunkIndex) {
        String groupText = sections.stream()
                .map(ParsedDocument.Section::text)
                .filter(text -> !text.isBlank())
                .map(String::strip)
                .collect(Collectors.joining("\n\n"));
        if (groupText.isEmpty()) {
            return;
        }

        int chunkIndex = firstChunkIndex;
        for (TokenWindowSplitter.ChunkSpan window : splitter.splitSpans(groupText)) {
            String text = window.text();
            String contentHash = Hashing.sha256(text);
            String idSource = context.documentId() + "|" + context.versionId() + "|"
                    + chunkIndex + "|" + contentHash;
            String chunkId = UUID.nameUUIDFromBytes(idSource.getBytes(StandardCharsets.UTF_8)).toString();

            spans.add(new DocumentChunkSpan(
                    new DocumentChunk(
                            chunkId,
                            context.documentId(),
                            context.versionId(),
                            chunkIndex,
                            context.sourceUri(),
                            groupKey.headingPath(),
                            groupKey.pageNumber(),
                            text,
                            encoding.countTokensOrdinary(text),
                            contentHash,
                            context.indexConfigHash(),
                            DocumentParserRegistry.PARSER_VERSION,
                            STRATEGY,
                            createdAt),
                    window.start(),
                    window.end()));
            chunkIndex++;
        }
    }

    private record GroupKey(List<String> headingPath, Integer pageNumber) {

        private GroupKey {
            headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
        }
    }
}