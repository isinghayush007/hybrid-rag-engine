package io.github.isinghayush007.hybridrag.document;

import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentRecord;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionRecord;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public class DocumentRepository {

    private static final String DOCUMENT_SELECT = """
            SELECT d.document_id, d.source_uri, d.source_name, d.content_sha256, d.active_version_id,
                   v.status, v.chunk_count, v.index_config_hash, d.created_at, d.updated_at
            FROM documents d
            LEFT JOIN document_versions v ON v.version_id = COALESCE(
                d.active_version_id,
                (SELECT latest.version_id FROM document_versions latest
                 WHERE latest.document_id = d.document_id
                   AND latest.content_sha256 = d.content_sha256
                 ORDER BY latest.created_at DESC, latest.version_seq DESC
                 LIMIT 1))
            """;

    private static final String VERSION_SELECT = """
            SELECT version_id, document_id, content_sha256, status, chunk_count,
                   error_code, error_message, index_config_hash, created_at, ready_at
            FROM document_versions
            """;

    private final DatabaseClient databaseClient;

    public DocumentRepository(DatabaseClient databaseClient) {
        this.databaseClient = databaseClient;
    }

    public Mono<DocumentRecord> findBySourceUri(String sourceUri) {
        return databaseClient.sql(DOCUMENT_SELECT + "WHERE d.source_uri = :sourceUri")
                .bind("sourceUri", sourceUri)
                .map(this::mapDocument)
                .one();
    }

    public Mono<DocumentRecord> findById(String documentId) {
        return databaseClient.sql(DOCUMENT_SELECT + "WHERE d.document_id = :documentId")
                .bind("documentId", documentId)
                .map(this::mapDocument)
                .one();
    }

    public Flux<DocumentRecord> findAll() {
        return databaseClient.sql(DOCUMENT_SELECT + "ORDER BY d.created_at DESC, d.document_id")
                .map(this::mapDocument)
                .all();
    }

    public Mono<VersionRecord> findVersion(String versionId) {
        return databaseClient.sql(VERSION_SELECT + "WHERE version_id = :versionId")
                .bind("versionId", versionId)
                .map(this::mapVersion)
                .one();
    }

    public Flux<VersionRecord> findVersions(String documentId) {
        return databaseClient.sql(VERSION_SELECT
                        + "WHERE document_id = :documentId ORDER BY created_at DESC, version_seq DESC")
                .bind("documentId", documentId)
                .map(this::mapVersion)
                .all();
    }

    public Mono<Void> insertManifest(DocumentModels.IndexManifest manifest) {
        return databaseClient.sql("""
                        INSERT INTO index_manifests
                            (index_config_hash, parser_version, chunking_strategy, max_tokens,
                             overlap_tokens, embedding_model, embedding_dimension, qdrant_collection)
                        VALUES (:indexConfigHash, :parserVersion, :chunkingStrategy, :maxTokens,
                                :overlapTokens, :embeddingModel, :embeddingDimension, :qdrantCollection)
                        ON CONFLICT (index_config_hash) DO NOTHING
                        """)
                .bind("indexConfigHash", manifest.indexConfigHash())
                .bind("parserVersion", manifest.parserVersion())
                .bind("chunkingStrategy", manifest.chunkingStrategy())
                .bind("maxTokens", manifest.maxTokens())
                .bind("overlapTokens", manifest.overlapTokens())
                .bind("embeddingModel", manifest.embeddingModel())
                .bind("embeddingDimension", manifest.embeddingDimension())
                .bind("qdrantCollection", manifest.qdrantCollection())
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> insertDocument(DocumentRecord document) {
        GenericExecuteSpec spec = databaseClient.sql("""
                        INSERT INTO documents
                            (document_id, source_uri, source_name, content_sha256, active_version_id,
                             created_at, updated_at)
                        VALUES (:documentId, :sourceUri, :sourceName, :contentSha256, :activeVersionId,
                                :createdAt, :updatedAt)
                        """)
                .bind("documentId", document.documentId())
                .bind("sourceUri", document.sourceUri())
                .bind("sourceName", document.sourceName())
                .bind("contentSha256", document.contentSha256());
        spec = bind(spec, "activeVersionId", document.activeVersionId(), String.class);
        spec = bind(spec, "createdAt", offsetDateTime(document.createdAt()), OffsetDateTime.class);
        spec = bind(spec, "updatedAt", offsetDateTime(document.updatedAt()), OffsetDateTime.class);
        return spec.fetch().rowsUpdated().then();
    }

    public Mono<Void> updateDocumentContent(String documentId, String sourceName, String contentSha256,
                                            Instant updatedAt) {
        return databaseClient.sql("""
                        UPDATE documents
                        SET source_name = :sourceName, content_sha256 = :contentSha256,
                            updated_at = :updatedAt
                        WHERE document_id = :documentId
                        """)
                .bind("sourceName", sourceName)
                .bind("contentSha256", contentSha256)
                .bind("updatedAt", offsetDateTime(updatedAt))
                .bind("documentId", documentId)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> insertVersion(VersionRecord version, String sourceName) {
        GenericExecuteSpec spec = databaseClient.sql("""
                        INSERT INTO document_versions
                            (version_id, document_id, content_sha256, source_name, status, parser_version,
                             chunking_strategy, index_config_hash, chunk_count, error_code,
                             error_message, created_at, ready_at)
                        VALUES (:versionId, :documentId, :contentSha256, :sourceName, :status,
                                :parserVersion, :chunkingStrategy, :indexConfigHash, :chunkCount,
                                :errorCode, :errorMessage, :createdAt, :readyAt)
                        """)
                .bind("versionId", version.versionId())
                .bind("documentId", version.documentId())
                .bind("contentSha256", version.contentSha256())
                .bind("sourceName", sourceName)
                .bind("status", version.status())
                .bind("parserVersion", DocumentParserRegistry.PARSER_VERSION)
                .bind("chunkingStrategy", DocumentChunker.STRATEGY)
                .bind("indexConfigHash", version.indexConfigHash());
        spec = bind(spec, "chunkCount", version.chunkCount(), Integer.class);
        spec = bind(spec, "errorCode", version.errorCode(), String.class);
        spec = bind(spec, "errorMessage", version.errorMessage(), String.class);
        spec = bind(spec, "createdAt", offsetDateTime(version.createdAt()), OffsetDateTime.class);
        spec = bind(spec, "readyAt", offsetDateTime(version.readyAt()), OffsetDateTime.class);
        return spec.fetch().rowsUpdated().then();
    }

    public Mono<Void> insertIngestionRun(String runId, String versionId, String status, Instant startedAt) {
        return databaseClient.sql("""
                        INSERT INTO ingestion_runs (run_id, version_id, status, started_at)
                        VALUES (:runId, :versionId, :status, :startedAt)
                        """)
                .bind("runId", runId)
                .bind("versionId", versionId)
                .bind("status", status)
                .bind("startedAt", offsetDateTime(startedAt))
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> markVersionReady(String versionId, int chunkCount, Instant readyAt) {
        return databaseClient.sql("""
                        UPDATE document_versions
                        SET status = 'READY', chunk_count = :chunkCount, ready_at = :readyAt,
                            error_code = NULL, error_message = NULL
                        WHERE version_id = :versionId
                        """)
                .bind("chunkCount", chunkCount)
                .bind("readyAt", offsetDateTime(readyAt))
                .bind("versionId", versionId)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> markVersionFailed(String versionId, String errorCode, String errorMessage) {
        GenericExecuteSpec spec = databaseClient.sql("""
                        UPDATE document_versions
                        SET status = 'FAILED', error_code = :errorCode, error_message = :errorMessage
                        WHERE version_id = :versionId AND status <> 'READY'
                        """)
                .bind("versionId", versionId);
        spec = bind(spec, "errorCode", errorCode, String.class);
        spec = bind(spec, "errorMessage", errorMessage, String.class);
        return spec.fetch().rowsUpdated().then();
    }

    public Mono<Void> activateVersion(String documentId, String versionId, String contentSha256,
                                      Instant updatedAt) {
        return databaseClient.sql("""
                        UPDATE documents
                        SET active_version_id = :versionId, updated_at = :updatedAt
                        WHERE document_id = :documentId
                          AND content_sha256 = :contentSha256
                          AND (
                              active_version_id IS NULL
                              OR (SELECT active.content_sha256 FROM document_versions active
                                  WHERE active.version_id = documents.active_version_id)
                                 <> :contentSha256
                              OR (SELECT incoming.version_seq FROM document_versions incoming
                                  WHERE incoming.version_id = :versionId)
                                 > (SELECT active.version_seq FROM document_versions active
                                    WHERE active.version_id = documents.active_version_id))
                        """)
                .bind("versionId", versionId)
                .bind("updatedAt", offsetDateTime(updatedAt))
                .bind("documentId", documentId)
                .bind("contentSha256", contentSha256)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<String> findVersionSourceName(String versionId) {
        return databaseClient.sql("SELECT source_name FROM document_versions WHERE version_id = :versionId")
                .bind("versionId", versionId)
                .map(row -> row.get("source_name", String.class))
                .one();
    }

    public Mono<Boolean> isReachable() {
        return databaseClient.sql("SELECT 1")
                .map(row -> row.get(0, Integer.class))
                .one()
                .hasElement();
    }

    public Mono<DocumentModels.IndexManifest> findIndexManifest(String indexConfigHash) {
        return databaseClient.sql("""
                        SELECT index_config_hash, parser_version, chunking_strategy, max_tokens,
                               overlap_tokens, embedding_model, embedding_dimension, qdrant_collection
                        FROM index_manifests WHERE index_config_hash = :indexConfigHash
                        """)
                .bind("indexConfigHash", indexConfigHash)
                .map((row, metadata) -> new DocumentModels.IndexManifest(
                        row.get("index_config_hash", String.class),
                        row.get("parser_version", String.class),
                        row.get("chunking_strategy", String.class),
                        row.get("max_tokens", Integer.class),
                        row.get("overlap_tokens", Integer.class),
                        row.get("embedding_model", String.class),
                        row.get("embedding_dimension", Integer.class),
                        row.get("qdrant_collection", String.class)))
                .one();
    }

    public Mono<Void> completeIngestionRun(String versionId, String status, String errorCode,
                                           String errorMessage, Instant completedAt) {
        GenericExecuteSpec spec = databaseClient.sql("""
                        UPDATE ingestion_runs
                        SET status = :status, error_code = :errorCode, error_message = :errorMessage,
                            completed_at = :completedAt
                        WHERE run_id = (
                            SELECT run_id FROM ingestion_runs
                            WHERE version_id = :versionId
                            ORDER BY started_at DESC, run_id DESC
                            LIMIT 1)
                          AND (status <> 'READY' OR :status = 'READY')
                        """)
                .bind("status", status)
                .bind("completedAt", offsetDateTime(completedAt))
                .bind("versionId", versionId);
        spec = bind(spec, "errorCode", errorCode, String.class);
        spec = bind(spec, "errorMessage", errorMessage, String.class);
        return spec.fetch().rowsUpdated().then();
    }

    public Mono<Void> clearActiveVersion(String documentId) {
        return databaseClient.sql("UPDATE documents SET active_version_id = NULL WHERE document_id = :documentId")
                .bind("documentId", documentId)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> deleteIngestionRuns(String documentId) {
        return databaseClient.sql("""
                        DELETE FROM ingestion_runs
                        WHERE version_id IN (
                            SELECT version_id FROM document_versions WHERE document_id = :documentId)
                        """)
                .bind("documentId", documentId)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Void> deleteVersions(String documentId) {
        return databaseClient.sql("DELETE FROM document_versions WHERE document_id = :documentId")
                .bind("documentId", documentId)
                .fetch()
                .rowsUpdated()
                .then();
    }

    public Mono<Long> deleteDocument(String documentId) {
        return databaseClient.sql("DELETE FROM documents WHERE document_id = :documentId")
                .bind("documentId", documentId)
                .fetch()
                .rowsUpdated();
    }

    public Flux<String> findActiveVersionIds(String indexConfigHash) {
        return databaseClient.sql("""
                        SELECT d.active_version_id FROM documents d
                        JOIN document_versions v ON v.version_id = d.active_version_id
                        WHERE d.active_version_id IS NOT NULL
                          AND v.status = 'READY'
                          AND v.index_config_hash = :indexConfigHash
                        ORDER BY d.document_id
                        """)
                .bind("indexConfigHash", indexConfigHash)
                .map(row -> row.get("active_version_id", String.class))
                .all();
    }

    public Flux<String> findContentHashes(String documentId) {
        return databaseClient.sql("""
                        SELECT DISTINCT content_sha256 FROM document_versions
                        WHERE document_id = :documentId
                        """)
                .bind("documentId", documentId)
                .map(row -> row.get("content_sha256", String.class))
                .all();
    }

    public Mono<Boolean> isContentReferenced(String contentSha256) {
        return databaseClient.sql("""
                        SELECT COUNT(*) AS count FROM document_versions
                        WHERE content_sha256 = :contentSha256
                        """)
                .bind("contentSha256", contentSha256)
                .map(row -> row.get("count", Long.class))
                .one()
                .map(count -> count > 0);
    }

    private DocumentRecord mapDocument(Row row, RowMetadata metadata) {
        return new DocumentRecord(
                row.get("document_id", String.class),
                row.get("source_uri", String.class),
                row.get("source_name", String.class),
                row.get("content_sha256", String.class),
                row.get("active_version_id", String.class),
                row.get("status", String.class),
                row.get("chunk_count", Integer.class),
                row.get("index_config_hash", String.class),
                instant(row.get("created_at")),
                instant(row.get("updated_at")));
    }

    private VersionRecord mapVersion(Row row, RowMetadata metadata) {
        return new VersionRecord(
                row.get("version_id", String.class),
                row.get("document_id", String.class),
                row.get("content_sha256", String.class),
                row.get("status", String.class),
                row.get("chunk_count", Integer.class),
                row.get("error_code", String.class),
                row.get("error_message", String.class),
                row.get("index_config_hash", String.class),
                instant(row.get("created_at")),
                instant(row.get("ready_at")));
    }

    private static GenericExecuteSpec bind(GenericExecuteSpec spec, String name, Object value,
                                           Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }

    private static OffsetDateTime offsetDateTime(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Object value) {
        return switch (value) {
            case null -> null;
            case Instant instant -> instant;
            case OffsetDateTime dateTime -> dateTime.toInstant();
            case ZonedDateTime dateTime -> dateTime.toInstant();
            case LocalDateTime dateTime -> dateTime.toInstant(ZoneOffset.UTC);
            case Timestamp timestamp -> timestamp.toInstant();
            default -> throw new IllegalStateException("Unsupported timestamp type: " + value.getClass());
        };
    }
}