package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.ChunkContext;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.DocumentIdentity;
import io.github.isinghayush007.hybridrag.document.DocumentIngestionService;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionView;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.DocumentService;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.document.ParsedDocument;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantCollectionStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Prepares the pinned evaluation corpus in the production indexes and builds the isolated
 * fixed-size baseline. A marker records the corpus/config inputs so repeated runs can reuse a
 * prepared index; a mismatch or {@code rebuild=true} rebuilds it.
 *
 * <p>When no dense retriever is selected the production index can be built sparse-only (Lucene and
 * registry rows, no embeddings/Qdrant), which keeps a BM25-only run keyless.
 */
@Service
public class EvaluationCorpusIndexer {

    private static final Logger LOGGER = LoggerFactory.getLogger(EvaluationCorpusIndexer.class);
    private static final int MARKER_SCHEMA_VERSION = 1;
    private static final String MARKER_FILE = "corpus-index-marker.json";
    private static final int BASELINE_INDEX_BATCH_SIZE = 64;

    private final EvaluationProperties properties;
    private final CorpusManifestLoader manifestLoader;
    private final DocumentParserRegistry parserRegistry;
    private final DocumentService documentService;
    private final DocumentIngestionService ingestionService;
    private final DocumentRepository documentRepository;
    private final LuceneChunkIndex luceneIndex;
    private final QdrantChunkIndex qdrantIndex;
    private final EvaluationRetriever retriever;
    private final OpenAiEmbeddingClient embeddingClient;
    private final IndexConfig indexConfig;
    private final RagProperties ragProperties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public EvaluationCorpusIndexer(
            EvaluationProperties properties,
            DocumentParserRegistry parserRegistry,
            DocumentService documentService,
            DocumentIngestionService ingestionService,
            DocumentRepository documentRepository,
            LuceneChunkIndex luceneIndex,
            QdrantChunkIndex qdrantIndex,
            EvaluationRetriever retriever,
            OpenAiEmbeddingClient embeddingClient,
            IndexConfig indexConfig,
            RagProperties ragProperties,
            ObjectMapper objectMapper,
            Clock clock) {
        this(properties, new CorpusManifestLoader(), parserRegistry, documentService,
                ingestionService, documentRepository, luceneIndex, qdrantIndex, retriever,
                embeddingClient, indexConfig, ragProperties, objectMapper, clock);
    }

    /** Test constructor with an explicit manifest loader. */
    public EvaluationCorpusIndexer(
            EvaluationProperties properties,
            CorpusManifestLoader manifestLoader,
            DocumentParserRegistry parserRegistry,
            DocumentService documentService,
            DocumentIngestionService ingestionService,
            DocumentRepository documentRepository,
            LuceneChunkIndex luceneIndex,
            QdrantChunkIndex qdrantIndex,
            EvaluationRetriever retriever,
            OpenAiEmbeddingClient embeddingClient,
            IndexConfig indexConfig,
            RagProperties ragProperties,
            ObjectMapper objectMapper,
            Clock clock) {
        this.properties = properties;
        this.manifestLoader = manifestLoader;
        this.parserRegistry = parserRegistry;
        this.documentService = documentService;
        this.ingestionService = ingestionService;
        this.documentRepository = documentRepository;
        this.luceneIndex = luceneIndex;
        this.qdrantIndex = qdrantIndex;
        this.retriever = retriever;
        this.embeddingClient = embeddingClient;
        this.indexConfig = indexConfig;
        this.ragProperties = ragProperties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Loads and verifies the pinned corpus without touching any index. Used by golden-only
     * verification, which must not require a database or Qdrant.
     */
    public PreparedCorpus loadVerifiedCorpus(GoldenSetMaterializer.Config materializerConfig)
            throws IOException {
        LoadedCorpus loaded = loadCorpus();
        return new PreparedCorpus(
                loaded.manifest(),
                loaded.corpusSha256(),
                loaded.corpusRoot(),
                materializerConfig,
                false,
                false);
    }

    public PreparedCorpus prepare(
            GoldenSetMaterializer.Config materializerConfig,
            boolean buildFixedBaseline,
            boolean requireHnsw,
            boolean sparseOnly) throws IOException {
        LoadedCorpus loaded = loadCorpus();
        CorpusManifest manifest = loaded.manifest();
        String corpusSha256 = loaded.corpusSha256();
        List<VerifiedPage> pages = loaded.pages();
        IndexMarker expected = new IndexMarker(
                MARKER_SCHEMA_VERSION,
                manifest.datasetVersion(),
                corpusSha256,
                indexConfig.hash(),
                materializerConfig.fixedIndexConfigHash(),
                normalized(properties.baselineLucenePath()),
                properties.baselineQdrantCollection(),
                manifest.pageCount(),
                !sparseOnly,
                buildFixedBaseline);

        IndexMarker existing = properties.rebuild() ? null : readMarker();
        boolean inputsMatch = existing != null && sameInputs(expected, existing);
        boolean denseCapability = !expected.denseIndexed()
                || (existing != null && existing.denseIndexed());
        boolean baselineCapability = !buildFixedBaseline
                || (existing != null && existing.fixedBaselineBuilt());
        boolean canSkip = !properties.rebuild()
                && inputsMatch
                && denseCapability
                && baselineCapability
                && (!requireHnsw
                        || (expected.denseIndexed()
                                && existing.denseIndexed()
                                && denseIndexReady()))
                && (!buildFixedBaseline || baselineHnswReady());
        if (canSkip) {
            LOGGER.info(
                    "Evaluation corpus index is current ({} pages, marker {}); skipping rebuild",
                    manifest.pageCount(), markerPath());
            return new PreparedCorpus(
                    manifest, corpusSha256, loaded.corpusRoot(), materializerConfig, false,
                    sparseOnly);
        }
        if (inputsMatch) {
            LOGGER.info(
                    "Evaluation corpus marker matches but required indexes are not ready; "
                            + "rebuilding");
        }

        if (properties.rebuild()) {
            deleteRegisteredPages(pages);
        }
        if (sparseOnly) {
            indexSparseOnly(pages);
        } else {
            indexThroughIngestion(pages);
        }
        if (buildFixedBaseline) {
            buildFixedBaseline(pages, materializerConfig);
        }
        if (requireHnsw) {
            awaitHnsw(qdrantIndex, "production");
        }
        if (buildFixedBaseline) {
            // The fixed baseline has its own Qdrant collection; it must be HNSW-ready even
            // when no production dense mode was selected.
            awaitHnsw(retriever.baselineQdrantIndex(), "fixed baseline");
        }
        writeMarker(new IndexMarker(
                expected.schemaVersion(),
                expected.datasetVersion(),
                expected.corpusManifestSha256(),
                expected.indexConfigHash(),
                expected.fixedIndexConfigHash(),
                expected.baselineLucenePath(),
                expected.baselineQdrantCollection(),
                expected.pageCount(),
                !sparseOnly || (inputsMatch && existing.denseIndexed()),
                buildFixedBaseline || (inputsMatch && existing.fixedBaselineBuilt())));
        LOGGER.info(
                "Prepared evaluation corpus: {} pages, {} index mode, fixed baseline {}",
                pages.size(),
                sparseOnly ? "BM25-only" : "dense+BM25",
                buildFixedBaseline ? "built" : "skipped");
        return new PreparedCorpus(
                manifest, corpusSha256, loaded.corpusRoot(), materializerConfig, true, sparseOnly);
    }

    public Path markerPath() {
        return Path.of(properties.outputPath()).resolve(MARKER_FILE);
    }

    private LoadedCorpus loadCorpus() throws IOException {
        Path manifestPath = Path.of(properties.corpusManifestPath());
        if (!Files.isRegularFile(manifestPath)) {
            throw new EvaluationSetupException(
                    "Evaluation corpus manifest not found: " + manifestPath
                            + ". Run scripts/fetch-evaluation-corpus.py first.");
        }
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        CorpusManifest manifest;
        try {
            manifest = manifestLoader.parse(
                    new String(manifestBytes, java.nio.charset.StandardCharsets.UTF_8),
                    ValidationMode.FULL);
        } catch (RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not load evaluation corpus manifest " + manifestPath + ": "
                            + error.getMessage(), error);
        }
        Path corpusRoot = Path.of(properties.corpusPath());
        return new LoadedCorpus(
                manifest,
                Hashing.sha256(manifestBytes),
                corpusRoot,
                verifyCorpus(manifest, corpusRoot));
    }

    private List<VerifiedPage> verifyCorpus(CorpusManifest manifest, Path corpusRoot) {
        Path root = corpusRoot.toAbsolutePath().normalize();
        List<VerifiedPage> verified = new ArrayList<>();
        for (CorpusManifest.Source source : manifest.sources()) {
            for (CorpusManifest.Page page : source.pages()) {
                Path file = root.resolve(page.file()).normalize();
                if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                    throw new EvaluationSetupException(
                            "Evaluation corpus file is missing: " + file
                                    + " (manifest entry " + page.file() + ")");
                }
                byte[] content;
                try {
                    content = Files.readAllBytes(file);
                } catch (IOException error) {
                    throw new EvaluationSetupException(
                            "Could not read evaluation corpus file " + file + ": "
                                    + error.getMessage(), error);
                }
                String actual = Hashing.sha256(content);
                if (!actual.equalsIgnoreCase(page.sha256())) {
                    throw new EvaluationSetupException(
                            "Evaluation corpus checksum mismatch for " + page.file()
                                    + ": expected " + page.sha256() + " but found " + actual);
                }
                verified.add(new VerifiedPage(page, content));
            }
        }
        return List.copyOf(verified);
    }

    private void deleteRegisteredPages(List<VerifiedPage> pages) {
        for (VerifiedPage page : pages) {
            String documentId = DocumentIdentity.documentId(page.page().url());
            try {
                documentService.delete(documentId).block(timeout());
            } catch (RuntimeException error) {
                throw new EvaluationSetupException(
                        "Could not clear existing document for " + page.page().url() + ": "
                                + rootMessage(error), error);
            }
        }
    }

    private void indexThroughIngestion(List<VerifiedPage> pages) {
        for (VerifiedPage page : pages) {
            String sourceUri = page.page().url();
            IngestionResponse response;
            try {
                response = documentService
                        .register(page.page().file(), null, page.content(), sourceUri)
                        .map(result -> result.response())
                        .block(timeout());
            } catch (RuntimeException error) {
                throw new EvaluationSetupException(
                        "Could not register evaluation page " + sourceUri + ": "
                                + rootMessage(error), error);
            }
            if (response == null) {
                throw new EvaluationSetupException(
                        "Could not register evaluation page " + sourceUri + ": no response");
            }
            String versionId = response.versionId();
            try {
                ingestionService.ingest(versionId).block(timeout());
            } catch (RuntimeException error) {
                throw new EvaluationSetupException(
                        "Ingestion failed for " + sourceUri + " (version " + versionId + "): "
                                + rootMessage(error), error);
            }
            requireReady(sourceUri, response.documentId(), versionId);
        }
    }

    private void requireReady(String sourceUri, String documentId, String versionId) {
        try {
            var view = documentService.get(documentId).block(timeout());
            if (view == null) {
                throw new EvaluationSetupException(
                        "Ingestion did not produce a document for " + sourceUri);
            }
            VersionView version = view.versions().stream()
                    .filter(candidate -> candidate.versionId().equals(versionId))
                    .findFirst()
                    .orElse(null);
            if (version == null) {
                throw new EvaluationSetupException(
                        "Ingestion did not produce version " + versionId + " for " + sourceUri);
            }
            if (!"READY".equals(version.status())) {
                throw new EvaluationSetupException(
                        "Ingestion failed for " + sourceUri + " (version " + versionId
                                + "): status=" + version.status()
                                + (version.errorMessage() == null
                                        ? "" : ", error=" + version.errorMessage()));
            }
        } catch (EvaluationSetupException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not verify ingestion for " + sourceUri + ": " + rootMessage(error),
                    error);
        }
    }

    /** Builds the production Lucene index without embedding/Qdrant calls. */
    private void indexSparseOnly(List<VerifiedPage> pages) {
        ChunkingConfig chunking = new ChunkingConfig(
                ragProperties.chunking().maxTokens(), ragProperties.chunking().overlapTokens());
        DocumentChunker chunker = new DocumentChunker(chunking);
        for (VerifiedPage page : pages) {
            String sourceUri = page.page().url();
            IngestionResponse response;
            try {
                response = documentService
                        .register(page.page().file(), null, page.content(), sourceUri)
                        .map(result -> result.response())
                        .block(timeout());
            } catch (RuntimeException error) {
                throw new EvaluationSetupException(
                        "Could not register evaluation page " + sourceUri + ": "
                                + rootMessage(error), error);
            }
            if (response == null) {
                throw new EvaluationSetupException(
                        "Could not register evaluation page " + sourceUri + ": no response");
            }
            try {
                ParsedDocument parsed = parserRegistry.parse(
                        page.page().file(), null, page.content(), sourceUri);
                List<DocumentChunk> chunks = chunker.chunk(parsed, new ChunkContext(
                        response.documentId(),
                        response.versionId(),
                        sourceUri,
                        indexConfig.hash()));
                if (chunks.isEmpty()) {
                    throw new EvaluationSetupException(
                            "No chunks produced for " + sourceUri);
                }
                Instant now = clock.instant();
                luceneIndex.deleteByVersion(response.versionId())
                        .then(luceneIndex.indexChunks(chunks))
                        .then(documentRepository.markVersionReady(
                                response.versionId(), chunks.size(), now))
                        .then(documentRepository.activateVersion(
                                response.documentId(),
                                response.versionId(),
                                Hashing.sha256(page.content()),
                                now))
                        .then(documentRepository.completeIngestionRun(
                                response.versionId(), "READY", null, null, now))
                        .block(timeout());
            } catch (EvaluationSetupException error) {
                throw error;
            } catch (Exception error) {
                throw new EvaluationSetupException(
                        "Sparse indexing failed for " + sourceUri + ": " + rootMessage(error),
                        error);
            }
        }
    }

    private void buildFixedBaseline(
            List<VerifiedPage> pages, GoldenSetMaterializer.Config config) throws IOException {
        FixedSizeDocumentChunker chunker = new FixedSizeDocumentChunker(config.fixedChunking());
        List<DocumentChunk> chunks = new ArrayList<>();
        for (VerifiedPage page : pages) {
            String sourceUri = page.page().url();
            ParsedDocument parsed;
            try {
                parsed = parserRegistry.parse(
                        page.page().file(), null, page.content(), sourceUri);
            } catch (IOException error) {
                throw new EvaluationSetupException(
                        "Could not parse evaluation page " + sourceUri + ": "
                                + error.getMessage(), error);
            }
            String documentId = DocumentIdentity.documentId(sourceUri);
            String contentSha256 = Hashing.sha256(page.content());
            String versionId = DocumentIdentity.versionId(
                    documentId, contentSha256, config.fixedIndexConfigHash());
            chunks.addAll(chunker.chunk(parsed, new ChunkContext(
                    documentId, versionId, sourceUri, config.fixedIndexConfigHash())));
        }
        List<String> texts = chunks.stream().map(DocumentChunk::text).toList();
        List<float[]> embeddings;
        try {
            embeddings = embeddingClient.embed(texts).block(timeout());
        } catch (RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not embed fixed baseline chunks: " + rootMessage(error), error);
        }
        if (embeddings == null || embeddings.size() != chunks.size()) {
            throw new EvaluationSetupException(
                    "Fixed baseline embedding count did not match chunk count");
        }
        try {
            retriever.indexBaselineInBatches(
                    chunks, embeddings, BASELINE_INDEX_BATCH_SIZE, true).block(timeout());
        } catch (RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not index fixed baseline: " + rootMessage(error), error);
        }
    }

    private boolean denseIndexReady() {
        try {
            QdrantCollectionStatus status = qdrantIndex.collectionStatus().block(timeout());
            return status != null && status.isReady();
        } catch (RuntimeException error) {
            return false;
        }
    }

    private boolean baselineHnswReady() {
        try {
            QdrantChunkIndex baseline = retriever.baselineQdrantIndex();
            if (baseline == null) {
                return false;
            }
            QdrantCollectionStatus status = baseline.collectionStatus().block(timeout());
            return status != null && status.isReady();
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void awaitHnsw(QdrantChunkIndex index, String label) {
        long deadline = System.nanoTime() + Duration.ofSeconds(properties.hnswTimeoutSeconds()).toNanos();
        QdrantCollectionStatus last = null;
        while (System.nanoTime() < deadline) {
            try {
                last = index.collectionStatus().block(pollTimeout());
            } catch (RuntimeException error) {
                last = null;
            }
            if (last != null && last.isReady()) {
                LOGGER.info(
                        "{} Qdrant HNSW ready: points={}, indexedVectors={}",
                        label, last.pointsCount(), last.indexedVectorsCount());
                return;
            }
            sleep();
        }
        String detail = last == null
                ? "collection unavailable"
                : "status=" + last.status()
                        + ", points=" + last.pointsCount()
                        + ", indexedVectors=" + last.indexedVectorsCount();
        throw new EvaluationSetupException(
                label + " Qdrant HNSW is not ready (" + detail + "). "
                        + "Configure Qdrant to build an HNSW index before evaluating dense retrieval.");
    }

    private IndexMarker readMarker() {
        Path path = markerPath();
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            return objectMapper.readValue(path.toFile(), IndexMarker.class);
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Ignoring unreadable evaluation index marker {}: {}",
                    path, error.getMessage());
            return null;
        }
    }

    private static boolean sameInputs(IndexMarker first, IndexMarker second) {
        return first.schemaVersion() == second.schemaVersion()
                && first.datasetVersion().equals(second.datasetVersion())
                && first.corpusManifestSha256().equals(second.corpusManifestSha256())
                && first.indexConfigHash().equals(second.indexConfigHash())
                && first.fixedIndexConfigHash().equals(second.fixedIndexConfigHash())
                && first.baselineLucenePath().equals(second.baselineLucenePath())
                && first.baselineQdrantCollection().equals(second.baselineQdrantCollection())
                && first.pageCount() == second.pageCount();
    }

    private void writeMarker(IndexMarker marker) {
        Path path = markerPath();
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), marker);
            Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            throw new EvaluationSetupException(
                    "Could not write evaluation index marker " + path + ": "
                            + error.getMessage(), error);
        }
    }

    private void sleep() {
        try {
            Thread.sleep(properties.pollIntervalMillis());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new EvaluationSetupException("Interrupted while waiting for evaluation indexes");
        }
    }

    private Duration timeout() {
        return Duration.ofSeconds(properties.indexingTimeoutSeconds());
    }

    private Duration pollTimeout() {
        return Duration.ofMillis(Math.max(1000, properties.pollIntervalMillis()));
    }

    private static String normalized(String path) {
        return Path.of(path).toAbsolutePath().normalize().toString();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : current.getClass().getSimpleName() + ": " + message;
    }

    private record LoadedCorpus(
            CorpusManifest manifest,
            String corpusSha256,
            Path corpusRoot,
            List<VerifiedPage> pages) {
    }

    /** Verified page bytes read before any indexing starts. */
    private record VerifiedPage(CorpusManifest.Page page, byte[] content) {
    }

    /** Marker contents; record equality is the match test. */
    public record IndexMarker(
            int schemaVersion,
            String datasetVersion,
            String corpusManifestSha256,
            String indexConfigHash,
            String fixedIndexConfigHash,
            String baselineLucenePath,
            String baselineQdrantCollection,
            int pageCount,
            boolean denseIndexed,
            boolean fixedBaselineBuilt) {
    }

    /** Corpus state shared with golden-set preparation and reporting. */
    public record PreparedCorpus(
            CorpusManifest manifest,
            String corpusManifestSha256,
            Path corpusRoot,
            GoldenSetMaterializer.Config materializerConfig,
            boolean rebuilt,
            boolean sparseOnly) {
    }
}