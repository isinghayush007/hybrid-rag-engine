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

    static final String STRATEGY = "heading-aware-packed-token-window-v2";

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
        List<ParsedDocument.Section> group = new ArrayList<>();
        GroupKey groupKey = null;
        Instant createdAt = clock.instant();

        for (ParsedDocument.Section section : document.sections()) {
            GroupKey sectionKey = new GroupKey(section.headingPath(), section.pageNumber());
            if (groupKey != null && !groupKey.equals(sectionKey)) {
                appendGroup(chunks, group, groupKey, splitter, context, createdAt);
                group = new ArrayList<>();
            }
            groupKey = sectionKey;
            group.add(section);
        }
        if (groupKey != null) {
            appendGroup(chunks, group, groupKey, splitter, context, createdAt);
        }
        return List.copyOf(chunks);
    }

    private void appendGroup(
            List<DocumentChunk> chunks,
            List<ParsedDocument.Section> sections,
            GroupKey groupKey,
            TokenWindowSplitter splitter,
            ChunkContext context,
            Instant createdAt) {
        StringBuilder groupText = new StringBuilder();
        for (ParsedDocument.Section section : sections) {
            if (section.text().isBlank()) {
                continue;
            }
            if (!groupText.isEmpty()) {
                groupText.append("\n\n");
            }
            groupText.append(section.text().strip());
        }
        if (groupText.isEmpty()) {
            return;
        }

        for (String text : splitter.split(groupText.toString())) {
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
                    groupKey.headingPath(),
                    groupKey.pageNumber(),
                    text,
                    encoding.countTokensOrdinary(text),
                    contentHash,
                    context.indexConfigHash(),
                    DocumentParserRegistry.PARSER_VERSION,
                    STRATEGY,
                    createdAt));
        }
    }

    private record GroupKey(List<String> headingPath, Integer pageNumber) {

        private GroupKey {
            headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
        }
    }
}
