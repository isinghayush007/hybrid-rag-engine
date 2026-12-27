package io.github.isinghayush007.hybridrag.index.lucene;

import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@Lazy
public class LuceneChunkIndex implements AutoCloseable {

    private static final String CHUNK_ID = "chunk_id";
    private static final String DOCUMENT_ID = "document_id";
    private static final String VERSION_ID = "version_id";
    private static final String TEXT = "text";
    private static final String HEADING_PATH = "heading_path";
    private static final String SOURCE_URI = "source_uri";
    private static final String PAGE_NUMBER = "page_number";
    private static final String TOKEN_COUNT = "token_count";
    private static final String CONTENT_SHA256 = "content_sha256";
    private static final String INDEX_CONFIG_HASH = "index_config_hash";

    private final Directory directory;
    private final IndexWriter writer;
    private final Analyzer analyzer;
    private final AtomicBoolean closed = new AtomicBoolean();

    public LuceneChunkIndex(LuceneProperties properties) {
        Path path = Path.of(properties.path());
        this.analyzer = new StandardAnalyzer();
        Directory directory = null;
        try {
            Files.createDirectories(path);
            directory = FSDirectory.open(path);
            IndexWriterConfig config = new IndexWriterConfig(analyzer);
            config.setSimilarity(new BM25Similarity());
            this.writer = new IndexWriter(directory, config);
            this.directory = directory;
        } catch (IOException | RuntimeException e) {
            closeSuppressing(directory, e);
            closeSuppressing(analyzer, e);
            if (e instanceof IOException ioException) {
                throw new UncheckedIOException("Unable to open Lucene index at " + path, ioException);
            }
            throw (RuntimeException) e;
        }
    }

    public Mono<Void> checkReadable() {
        return Mono.<Void>fromCallable(() -> {
            try (DirectoryReader ignored = DirectoryReader.open(writer)) {
                return null;
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> indexChunks(List<DocumentChunk> chunks) {
        return Mono.<Void>fromRunnable(() -> {
            chunks.forEach(chunk -> addDocument(toDocument(chunk)));
            commit();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> deleteByDocument(String documentId) {
        return deleteByTerm(DOCUMENT_ID, documentId);
    }

    public Mono<Void> deleteByVersion(String versionId) {
        return deleteByTerm(VERSION_ID, versionId);
    }

    private Mono<Void> deleteByTerm(String field, String value) {
        return Mono.<Void>fromRunnable(() -> {
            try {
                writer.deleteDocuments(new Term(field, value));
                writer.commit();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** Removes every document from this index. Used only by the isolated evaluation baseline. */
    public Mono<Void> deleteAll() {
        return Mono.<Void>fromRunnable(() -> {
            try {
                writer.deleteAll();
                writer.commit();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<List<ChunkHit>> search(String query, int limit) {
        if (limit < 1) {
            return Mono.error(new IllegalArgumentException("Search limit must be positive"));
        }
        if (query == null || query.isBlank()) {
            return Mono.just(List.of());
        }
        return Mono.fromCallable(() -> searchIndex(query, limit, null))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<List<ChunkHit>> search(String query, int limit, List<String> versionIds) {
        if (versionIds == null || versionIds.isEmpty()) {
            return Mono.just(List.of());
        }
        if (limit < 1) {
            return Mono.error(new IllegalArgumentException("Search limit must be positive"));
        }
        if (query == null || query.isBlank()) {
            return Mono.just(List.of());
        }
        return Mono.fromCallable(() -> searchIndex(query, limit, versionIds))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PreDestroy
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Throwable failure = null;
        failure = closeCollecting(writer, failure);
        failure = closeCollecting(directory, failure);
        failure = closeCollecting(analyzer, failure);
        if (failure instanceof IOException ioException) {
            throw new UncheckedIOException("Failed to close Lucene index", ioException);
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw new IllegalStateException("Failed to close Lucene index", failure);
        }
    }

    private void addDocument(Document document) {
        try {
            writer.updateDocument(new Term(CHUNK_ID, document.get(CHUNK_ID)), document);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void commit() {
        try {
            writer.commit();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<ChunkHit> searchIndex(String query, int limit, List<String> versionIds) {
        try (DirectoryReader reader = DirectoryReader.open(writer)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            searcher.setSimilarity(new BM25Similarity());
            QueryParser parser = new QueryParser(TEXT, analyzer);
            Query parsedQuery = parser.parse(QueryParser.escape(query));
            Query searchQuery = parsedQuery;
            if (versionIds != null && !versionIds.isEmpty()) {
                Query versionFilter = new TermInSetQuery(
                        VERSION_ID, versionIds.stream().map(BytesRef::new).toList());
                searchQuery = new BooleanQuery.Builder()
                        .add(parsedQuery, BooleanClause.Occur.MUST)
                        .add(versionFilter, BooleanClause.Occur.FILTER)
                        .build();
            }
            TopDocs topDocs = searcher.search(searchQuery, limit);
            return Arrays.stream(topDocs.scoreDocs)
                    .map(scoreDoc -> toChunkHit(searcher, scoreDoc))
                    .toList();
        } catch (IOException | ParseException | UncheckedIOException e) {
            throw new LuceneSearchException("Lucene search failed", e);
        }
    }

    private ChunkHit toChunkHit(IndexSearcher searcher, ScoreDoc scoreDoc) {
        try {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            return new ChunkHit(
                    document.get(CHUNK_ID),
                    document.get(DOCUMENT_ID),
                    document.get(VERSION_ID),
                    document.get(TEXT),
                    scoreDoc.score,
                    document.get(SOURCE_URI),
                    headingPath(document.get(HEADING_PATH)),
                    pageNumber(document.get(PAGE_NUMBER)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> headingPath(String storedHeadingPath) {
        return storedHeadingPath == null || storedHeadingPath.isBlank()
                ? List.of()
                : List.of(storedHeadingPath.split(" > "));
    }

    private static Integer pageNumber(String storedPageNumber) {
        if (storedPageNumber == null) {
            return null;
        }
        int pageNumber = Integer.parseInt(storedPageNumber);
        return pageNumber == -1 ? null : pageNumber;
    }

    private Document toDocument(DocumentChunk chunk) {
        Document document = new Document();
        document.add(new StringField(CHUNK_ID, nullToEmpty(chunk.chunkId()), Field.Store.YES));
        document.add(new StringField(DOCUMENT_ID, nullToEmpty(chunk.documentId()), Field.Store.YES));
        document.add(new StringField(VERSION_ID, nullToEmpty(chunk.versionId()), Field.Store.YES));
        document.add(new TextField(TEXT, nullToEmpty(chunk.text()), Field.Store.YES));
        document.add(new TextField(HEADING_PATH, String.join(" > ", chunk.headingPath()), Field.Store.YES));
        document.add(new StringField(SOURCE_URI, nullToEmpty(chunk.sourceUri()), Field.Store.YES));
        document.add(new StoredField(PAGE_NUMBER, chunk.pageNumber() == null ? -1 : chunk.pageNumber()));
        document.add(new StoredField(TOKEN_COUNT, chunk.tokenCount()));
        document.add(new StringField(CONTENT_SHA256, nullToEmpty(chunk.contentSha256()), Field.Store.YES));
        document.add(new StringField(INDEX_CONFIG_HASH, nullToEmpty(chunk.indexConfigHash()), Field.Store.YES));
        return document;
    }

    private static Throwable closeCollecting(AutoCloseable resource, Throwable failure) {
        try {
            resource.close();
        } catch (Throwable closeFailure) {
            if (failure == null) {
                return closeFailure;
            }
            failure.addSuppressed(closeFailure);
        }
        return failure;
    }

    private static void closeSuppressing(AutoCloseable resource, Throwable failure) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Throwable closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}