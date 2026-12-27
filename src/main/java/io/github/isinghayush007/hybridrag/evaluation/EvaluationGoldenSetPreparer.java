package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Loads or materializes the paired golden projections and validates them in full mode. */
@Service
public class EvaluationGoldenSetPreparer {

    private static final Logger LOGGER = LoggerFactory.getLogger(EvaluationGoldenSetPreparer.class);

    private final EvaluationProperties properties;
    private final GoldenSeedLoader seedLoader;
    private final GoldenSetLoader goldenLoader;
    private final GoldenSetManifestLoader manifestLoader;
    private final GoldenSetValidator validator;
    private final RagProperties ragProperties;

    @Autowired
    public EvaluationGoldenSetPreparer(
            EvaluationProperties properties,
            GoldenSetValidator validator,
            RagProperties ragProperties) {
        this(properties, new GoldenSeedLoader(), new GoldenSetLoader(),
                new GoldenSetManifestLoader(), validator, ragProperties);
    }

    /** Test constructor. */
    public EvaluationGoldenSetPreparer(
            EvaluationProperties properties,
            GoldenSeedLoader seedLoader,
            GoldenSetLoader goldenLoader,
            GoldenSetManifestLoader manifestLoader,
            GoldenSetValidator validator,
            RagProperties ragProperties) {
        this.properties = properties;
        this.seedLoader = seedLoader;
        this.goldenLoader = goldenLoader;
        this.manifestLoader = manifestLoader;
        this.validator = validator;
        this.ragProperties = ragProperties;
    }

    public PreparedGoldenSet prepare(EvaluationCorpusIndexer.PreparedCorpus corpus) {
        GoldenSetMaterializer.Config config = materializerConfig();
        List<GoldenSeed> seeds = loadSeeds();
        if (properties.materializeGolden()) {
            return materialize(corpus, config, seeds);
        }
        return loadExisting(corpus, config);
    }

    /** Runtime chunking/index configuration used by both projections and the baseline. */
    public GoldenSetMaterializer.Config materializerConfig() {
        ChunkingConfig chunking = new ChunkingConfig(
                ragProperties.chunking().maxTokens(), ragProperties.chunking().overlapTokens());
        return new GoldenSetMaterializer.Config(
                chunking,
                chunking,
                IndexConfig.hashFor(ragProperties, DocumentChunker.STRATEGY),
                IndexConfig.hashFor(ragProperties, FixedSizeDocumentChunker.STRATEGY));
    }

    private List<GoldenSeed> loadSeeds() {
        Path seedPath = Path.of(properties.goldenSeedPath());
        if (!Files.isRegularFile(seedPath)) {
            throw new EvaluationSetupException(
                    "Golden seed file not found: " + seedPath
                            + ". Restore evaluation/golden-seed-v1.jsonl or configure "
                            + "rag.evaluation.golden-seed-path.");
        }
        try {
            return seedLoader.load(seedPath);
        } catch (IOException | RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not load golden seed " + seedPath + ": " + error.getMessage(), error);
        }
    }

    private PreparedGoldenSet materialize(
            EvaluationCorpusIndexer.PreparedCorpus corpus,
            GoldenSetMaterializer.Config config,
            List<GoldenSeed> seeds) {
        Path outputDirectory = Path.of(properties.outputPath());
        try {
            GoldenSetMaterializer materializer = new GoldenSetMaterializer(config);
            GoldenSetMaterializer.MaterializationResult result = materializer.materialize(
                    Path.of(properties.corpusManifestPath()),
                    corpus.corpusRoot(),
                    seeds,
                    outputDirectory,
                    ValidationMode.FULL);
            validator.validateFiles(
                    Path.of(properties.corpusManifestPath()),
                    corpus.corpusRoot(),
                    outputDirectory,
                    config,
                    ValidationMode.FULL);
            LOGGER.info(
                    "Materialized and validated golden projections in {} ({} questions)",
                    outputDirectory, result.headingExamples().size());
            return new PreparedGoldenSet(
                    result.headingExamples(),
                    result.fixedExamples(),
                    result.manifest(),
                    Hashing.sha256(result.manifestJson()),
                    outputDirectory);
        } catch (IOException | RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not materialize golden projections into " + outputDirectory + ": "
                            + error.getMessage(), error);
        }
    }

    private PreparedGoldenSet loadExisting(
            EvaluationCorpusIndexer.PreparedCorpus corpus,
            GoldenSetMaterializer.Config config) {
        Path headingPath = Path.of(properties.headingGoldenPath());
        Path fixedPath = Path.of(properties.fixedGoldenPath());
        Path manifestPath = Path.of(properties.goldenManifestPath());
        requireFile(headingPath, "heading golden projection");
        requireFile(fixedPath, "fixed golden projection");
        requireFile(manifestPath, "golden manifest");
        try {
            byte[] headingBytes = Files.readAllBytes(headingPath);
            byte[] fixedBytes = Files.readAllBytes(fixedPath);
            GoldenSetManifest manifest = manifestLoader.load(manifestPath);
            verifyRawHash(manifest.heading(), headingBytes, "heading", headingPath);
            verifyRawHash(manifest.fixed(), fixedBytes, "fixed", fixedPath);
            List<GoldenExample> heading = goldenLoader.parse(
                    new String(headingBytes, java.nio.charset.StandardCharsets.UTF_8));
            List<GoldenExample> fixed = goldenLoader.parse(
                    new String(fixedBytes, java.nio.charset.StandardCharsets.UTF_8));
            validator.validate(
                    corpus.manifest(),
                    corpus.corpusManifestSha256(),
                    corpus.corpusRoot(),
                    manifest,
                    heading,
                    fixed,
                    config,
                    ValidationMode.FULL);
            LOGGER.info(
                    "Validated golden projections: {} questions, dataset {}",
                    heading.size(), manifest.datasetVersion());
            return new PreparedGoldenSet(
                    heading,
                    fixed,
                    manifest,
                    Hashing.sha256(Files.readAllBytes(manifestPath)),
                    manifestPath.getParent());
        } catch (IOException | RuntimeException error) {
            throw new EvaluationSetupException(
                    "Could not validate golden projections. Run with --materialize-golden "
                            + "if they are missing or stale: " + error.getMessage(), error);
        }
    }

    private static void verifyRawHash(
            GoldenSetManifest.Projection projection, byte[] content, String name, Path path) {
        String actual = Hashing.sha256(content);
        if (!projection.sha256().equalsIgnoreCase(actual)) {
            throw new EvaluationSetupException(
                    "Golden " + name + " projection hash does not match manifest for " + path
                            + ": expected " + projection.sha256() + " but found " + actual);
        }
    }

    private static void requireFile(Path path, String label) {
        if (!Files.isRegularFile(path)) {
            throw new EvaluationSetupException(
                    label + " not found: " + path
                            + ". Run with --materialize-golden to create it.");
        }
    }

    /** Validated paired projections; index {@code i} is the same question in both lists. */
    public record PreparedGoldenSet(
            List<GoldenExample> heading,
            List<GoldenExample> fixed,
            GoldenSetManifest manifest,
            String manifestSha256,
            Path directory) {

        public PreparedGoldenSet {
            heading = heading == null ? List.of() : List.copyOf(heading);
            fixed = fixed == null ? List.of() : List.copyOf(fixed);
        }
    }
}