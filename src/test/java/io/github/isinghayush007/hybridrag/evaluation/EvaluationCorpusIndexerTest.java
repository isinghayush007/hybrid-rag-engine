package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentIdentity;
import io.github.isinghayush007.hybridrag.document.DocumentIngestionService;
import io.github.isinghayush007.hybridrag.document.DocumentModels.DocumentView;
import io.github.isinghayush007.hybridrag.document.DocumentModels.IngestionResponse;
import io.github.isinghayush007.hybridrag.document.DocumentModels.VersionView;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.DocumentRepository;
import io.github.isinghayush007.hybridrag.document.DocumentService;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.embedding.OpenAiEmbeddingClient;
import io.github.isinghayush007.hybridrag.index.lucene.LuceneChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantChunkIndex;
import io.github.isinghayush007.hybridrag.index.qdrant.QdrantCollectionStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;

class EvaluationCorpusIndexerTest {

    private static final String URL = "https://docs.example.test/guide";
    private static final String FILE = "guide.md";
    private static final byte[] CONTENT = """
            # Guide

            ## Alpha

            alpha beta gamma delta
            """.getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @TempDir
    Path tempDir;

    private final CorpusManifestLoader manifestLoader = mock(CorpusManifestLoader.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final DocumentIngestionService ingestionService = mock(DocumentIngestionService.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final LuceneChunkIndex luceneIndex = mock(LuceneChunkIndex.class);
    private final QdrantChunkIndex qdrantIndex = mock(QdrantChunkIndex.class);
    private final EvaluationRetriever retriever = mock(EvaluationRetriever.class);
    private final OpenAiEmbeddingClient embeddingClient = mock(OpenAiEmbeddingClient.class);
    private final QdrantChunkIndex baselineQdrant = mock(QdrantChunkIndex.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-27T00:00:00Z"), ZoneOffset.UTC);

    private Path corpusRoot;
    private Path manifestPath;
    private CorpusManifest manifest;
    private EvaluationProperties properties;
    private IndexConfig indexConfig;
    private GoldenSetMaterializer.Config materializerConfig;

    @BeforeEach
    void setUp() throws Exception {
        corpusRoot = Files.createDirectories(tempDir.resolve("corpus"));
        Files.write(corpusRoot.resolve(FILE), CONTENT);
        manifestPath = tempDir.resolve("corpus-v1.json");
        Files.writeString(manifestPath, "{\"datasetVersion\":\"test-v1\",\"sources\":[]}");
        manifest = new CorpusManifest("test-v1", List.of(new CorpusManifest.Source(
                "Example",
                "1.0",
                List.of("https://docs.example.test/"),
                LocalDate.parse("2026-12-27"),
                "Apache-2.0",
                "test terms",
                List.of(new CorpusManifest.Page(URL, FILE, Hashing.sha256(CONTENT))))));
        when(manifestLoader.parse(any(String.class), eq(ValidationMode.FULL)))
                .thenReturn(manifest);
        properties = EvaluationTestFixtures.properties(
                true,
                "fixed-hybrid,bm25",
                false,
                false,
                tempDir.resolve("output"),
                manifestPath,
                corpusRoot,
                java.util.Map.of());
        indexConfig = new IndexConfig(EvaluationTestFixtures.ragProperties());
        materializerConfig = new GoldenSetMaterializer.Config(
                new ChunkingConfig(400, 60),
                new ChunkingConfig(400, 60),
                "heading-config-hash",
                "fixed-config-hash");
    }

    @Test
    void skipsRebuildWhenMarkerMatches() throws Exception {
        writeMarker(new EvaluationCorpusIndexer.IndexMarker(
                1,
                "test-v1",
                Hashing.sha256(Files.readAllBytes(manifestPath)),
                indexConfig.hash(),
                "fixed-config-hash",
                Path.of(properties.baselineLucenePath()).toAbsolutePath().normalize().toString(),
                "evaluation_fixed_baseline_v1",
                1,
                true,
                true));

        when(retriever.baselineQdrantIndex()).thenReturn(baselineQdrant);
        when(baselineQdrant.collectionStatus()).thenReturn(Mono.just(ready()));

        EvaluationCorpusIndexer.PreparedCorpus result = indexer().prepare(
                materializerConfig, true, false, false);

        assertThat(result.rebuilt()).isFalse();
        assertThat(result.manifest().datasetVersion()).isEqualTo("test-v1");
        verifyNoInteractions(documentService, ingestionService, embeddingClient);
        verify(retriever, never()).indexBaselineInBatches(
                anyList(), anyList(), anyInt(), anyBoolean());
    }

    @Test
    void registersIngestsAndBuildsBaseline() throws Exception {
        String documentId = DocumentIdentity.documentId(URL);
        String versionId = DocumentIdentity.versionId(
                documentId, Hashing.sha256(CONTENT), indexConfig.hash());
        when(documentService.register(FILE, null, CONTENT, URL))
                .thenReturn(Mono.just(new io.github.isinghayush007.hybridrag.document
                        .RegistrationResult(
                        new IngestionResponse(documentId, versionId, "INDEXING"), true)));
        when(ingestionService.ingest(versionId)).thenReturn(Mono.empty());
        when(documentService.get(documentId)).thenReturn(Mono.just(new DocumentView(
                documentId, URL, FILE, versionId, "READY", 1, indexConfig.hash(),
                Instant.now(), Instant.now(), List.of(new VersionView(
                        versionId, "READY", Hashing.sha256(CONTENT), 1, null, null,
                        indexConfig.hash(), Instant.now(), Instant.now())))));
        when(qdrantIndex.collectionStatus()).thenReturn(Mono.just(ready()));
        when(retriever.baselineQdrantIndex()).thenReturn(baselineQdrant);
        when(baselineQdrant.collectionStatus()).thenReturn(Mono.just(ready()));
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return Mono.just(texts.stream().map(text -> new float[] {0.1f, 0.2f}).toList());
        });
        when(retriever.indexBaselineInBatches(anyList(), anyList(), anyInt(), eq(true)))
                .thenReturn(Mono.empty());

        EvaluationCorpusIndexer.PreparedCorpus result = indexer().prepare(
                materializerConfig, true, true, false);

        assertThat(result.rebuilt()).isTrue();
        verify(documentService).register(FILE, null, CONTENT, URL);
        verify(ingestionService).ingest(versionId);
        verify(retriever).indexBaselineInBatches(anyList(), anyList(), anyInt(), eq(true));
        assertThat(Files.readString(indexer().markerPath()))
                .contains("\"denseIndexed\" : true")
                .contains("\"fixedBaselineBuilt\" : true")
                .contains("\"corpusManifestSha256\"");
    }

    @Test
    void baselineHnswIsRequiredWhenProductionDenseIsNotSelected() throws Exception {
        stubFullIngestion();
        when(retriever.baselineQdrantIndex()).thenReturn(baselineQdrant);
        when(baselineQdrant.collectionStatus()).thenReturn(Mono.just(ready()));
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return Mono.just(texts.stream().map(text -> new float[] {0.1f, 0.2f}).toList());
        });
        when(retriever.indexBaselineInBatches(anyList(), anyList(), anyInt(), eq(true)))
                .thenReturn(Mono.empty());

        EvaluationCorpusIndexer.PreparedCorpus result = indexer().prepare(
                materializerConfig, true, false, false);

        assertThat(result.rebuilt()).isTrue();
        verify(baselineQdrant).collectionStatus();
        verifyNoInteractions(qdrantIndex);
    }

    @Test
    void baselineHnswTimeoutFailsEvenWhenProductionHnswIsNotRequired() {
        stubFullIngestion();
        when(retriever.baselineQdrantIndex()).thenReturn(baselineQdrant);
        when(baselineQdrant.collectionStatus()).thenReturn(Mono.just(
                new QdrantCollectionStatus("green", 10, 0, 10, 16, 100)));
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return Mono.just(texts.stream().map(text -> new float[] {0.1f, 0.2f}).toList());
        });
        when(retriever.indexBaselineInBatches(anyList(), anyList(), anyInt(), eq(true)))
                .thenReturn(Mono.empty());

        assertThatThrownBy(() -> indexer().prepare(materializerConfig, true, false, false))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("fixed baseline Qdrant HNSW is not ready");
        assertThat(Files.exists(indexer().markerPath())).isFalse();
    }

    @Test
    void sparseOnlyBuildUsesLuceneWithoutEmbeddings() throws Exception {
        String documentId = DocumentIdentity.documentId(URL);
        String versionId = DocumentIdentity.versionId(
                documentId, Hashing.sha256(CONTENT), indexConfig.hash());
        when(documentService.register(FILE, null, CONTENT, URL))
                .thenReturn(Mono.just(new io.github.isinghayush007.hybridrag.document
                        .RegistrationResult(
                        new IngestionResponse(documentId, versionId, "INDEXING"), true)));
        when(luceneIndex.deleteByVersion(versionId)).thenReturn(Mono.empty());
        when(luceneIndex.indexChunks(anyList())).thenReturn(Mono.empty());
        when(documentRepository.markVersionReady(eq(versionId), eq(1), any()))
                .thenReturn(Mono.empty());
        when(documentRepository.activateVersion(eq(documentId), eq(versionId), any(), any()))
                .thenReturn(Mono.empty());
        when(documentRepository.completeIngestionRun(eq(versionId), eq("READY"), any(), any(), any()))
                .thenReturn(Mono.empty());

        EvaluationCorpusIndexer.PreparedCorpus result = indexer().prepare(
                materializerConfig, false, false, true);

        assertThat(result.rebuilt()).isTrue();
        verify(luceneIndex).indexChunks(anyList());
        verifyNoInteractions(ingestionService, embeddingClient, retriever, qdrantIndex);
        assertThat(Files.readString(indexer().markerPath()))
                .contains("\"denseIndexed\" : false")
                .contains("\"fixedBaselineBuilt\" : false");
    }

    @Test
    void failsFastWhenCorpusFileIsMissing() {
        manifest = new CorpusManifest("test-v1", List.of(new CorpusManifest.Source(
                "Example", "1.0", List.of("https://docs.example.test/"),
                LocalDate.parse("2026-12-27"), "Apache-2.0", "terms",
                List.of(new CorpusManifest.Page(URL, "missing.md", "a".repeat(64))))));
        when(manifestLoader.parse(any(String.class), eq(ValidationMode.FULL)))
                .thenReturn(manifest);

        assertThatThrownBy(() -> indexer().prepare(materializerConfig, false, false, true))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("missing.md");
    }

    @Test
    void failsFastWhenChecksumDoesNotMatch() {
        manifest = new CorpusManifest("test-v1", List.of(new CorpusManifest.Source(
                "Example", "1.0", List.of("https://docs.example.test/"),
                LocalDate.parse("2026-12-27"), "Apache-2.0", "terms",
                List.of(new CorpusManifest.Page(URL, FILE, "b".repeat(64))))));
        when(manifestLoader.parse(any(String.class), eq(ValidationMode.FULL)))
                .thenReturn(manifest);

        assertThatThrownBy(() -> indexer().prepare(materializerConfig, false, false, true))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("checksum mismatch");
    }

    @Test
    void refusesToReportWhenHnswIsNotReady() {
        String documentId = DocumentIdentity.documentId(URL);
        String versionId = DocumentIdentity.versionId(
                documentId, Hashing.sha256(CONTENT), indexConfig.hash());
        when(documentService.register(FILE, null, CONTENT, URL))
                .thenReturn(Mono.just(new io.github.isinghayush007.hybridrag.document
                        .RegistrationResult(
                        new IngestionResponse(documentId, versionId, "INDEXING"), true)));
        when(ingestionService.ingest(versionId)).thenReturn(Mono.empty());
        when(documentService.get(documentId)).thenReturn(Mono.just(new DocumentView(
                documentId, URL, FILE, versionId, "READY", 1, indexConfig.hash(),
                Instant.now(), Instant.now(), List.of(new VersionView(
                        versionId, "READY", Hashing.sha256(CONTENT), 1, null, null,
                        indexConfig.hash(), Instant.now(), Instant.now())))));
        when(qdrantIndex.collectionStatus()).thenReturn(Mono.just(
                new QdrantCollectionStatus("green", 10, 0, 10, 16, 100)));

        assertThatThrownBy(() -> indexer().prepare(materializerConfig, false, true, false))
                .isInstanceOf(EvaluationSetupException.class)
                .hasMessageContaining("HNSW is not ready");
        assertThat(Files.exists(indexer().markerPath())).isFalse();
        verify(retriever, never()).indexBaselineInBatches(
                anyList(), anyList(), anyInt(), anyBoolean());
    }

    private void stubFullIngestion() {
        String documentId = DocumentIdentity.documentId(URL);
        String versionId = DocumentIdentity.versionId(
                documentId, Hashing.sha256(CONTENT), indexConfig.hash());
        when(documentService.register(FILE, null, CONTENT, URL))
                .thenReturn(Mono.just(new io.github.isinghayush007.hybridrag.document
                        .RegistrationResult(
                        new IngestionResponse(documentId, versionId, "INDEXING"), true)));
        when(ingestionService.ingest(versionId)).thenReturn(Mono.empty());
        when(documentService.get(documentId)).thenReturn(Mono.just(new DocumentView(
                documentId, URL, FILE, versionId, "READY", 1, indexConfig.hash(),
                Instant.now(), Instant.now(), List.of(new VersionView(
                        versionId, "READY", Hashing.sha256(CONTENT), 1, null, null,
                        indexConfig.hash(), Instant.now(), Instant.now())))));
    }

    private EvaluationCorpusIndexer indexer() {
        return new EvaluationCorpusIndexer(
                properties,
                manifestLoader,
                new DocumentParserRegistry(),
                documentService,
                ingestionService,
                documentRepository,
                luceneIndex,
                qdrantIndex,
                retriever,
                embeddingClient,
                indexConfig,
                EvaluationTestFixtures.ragProperties(),
                objectMapper,
                clock);
    }

    private void writeMarker(EvaluationCorpusIndexer.IndexMarker marker) throws Exception {
        Path path = indexer().markerPath();
        Files.createDirectories(path.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), marker);
    }

    private static QdrantCollectionStatus ready() {
        return new QdrantCollectionStatus("green", 10, 10, 10, 16, 100);
    }
}