package io.github.isinghayush007.hybridrag.index.lucene;

/** An expected Lucene search failure, such as an index I/O or query-parse error. */
public class LuceneSearchException extends RuntimeException {

    public LuceneSearchException(String message) {
        super(message);
    }

    public LuceneSearchException(String message, Throwable cause) {
        super(message, cause);
    }
}