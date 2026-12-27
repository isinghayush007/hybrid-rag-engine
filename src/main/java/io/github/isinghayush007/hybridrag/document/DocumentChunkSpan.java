package io.github.isinghayush007.hybridrag.document;

/** A chunk and its exact character span in the text it was split from. */
public record DocumentChunkSpan(DocumentChunk chunk, int start, int end) {

    public DocumentChunkSpan {
        if (chunk == null) {
            throw new IllegalArgumentException("chunk must not be null");
        }
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("span must be a valid range");
        }
    }
}