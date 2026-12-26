package io.github.isinghayush007.hybridrag.document;

import java.time.Instant;
import java.util.List;

public record DocumentChunk(
        String chunkId,
        String documentId,
        String versionId,
        int chunkIndex,
        String sourceUri,
        List<String> headingPath,
        Integer pageNumber,
        String text,
        int tokenCount,
        String contentSha256,
        String indexConfigHash,
        String parserVersion,
        String chunkingStrategy,
        Instant createdAt) {

    public DocumentChunk {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }

    /** Heading path for display; blank placeholders that preserve skipped levels are omitted. */
    public List<String> displayHeadingPath() {
        return HeadingPaths.displayPath(headingPath);
    }
}
