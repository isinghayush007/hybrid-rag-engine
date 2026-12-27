package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import io.github.isinghayush007.hybridrag.document.ChunkContext;
import io.github.isinghayush007.hybridrag.document.ChunkingConfig;
import io.github.isinghayush007.hybridrag.document.DocumentChunk;
import io.github.isinghayush007.hybridrag.document.DocumentChunker;
import io.github.isinghayush007.hybridrag.document.DocumentChunkSpan;
import io.github.isinghayush007.hybridrag.document.DocumentIdentity;
import io.github.isinghayush007.hybridrag.document.DocumentParserRegistry;
import io.github.isinghayush007.hybridrag.document.Hashing;
import io.github.isinghayush007.hybridrag.document.IndexConfig;
import io.github.isinghayush007.hybridrag.document.ParsedDocument;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Materializes authored {@link GoldenSeed} records into the heading-aware and fixed-size golden
 * projections.
 *
 * <p>The materializer verifies the pinned corpus bytes, derives document/version IDs with
 * {@link DocumentIdentity}, resolves evidence anchors to chunk IDs, and writes deterministic JSONL
 * projections plus a provenance manifest. Re-running with the same inputs produces byte-identical
 * files. Evidence anchors first prove that the authored evidence occurs exactly
 * {@code expectedMatchCount} times in the source; every chunk intersecting an evidence span is
 * then returned as a gold chunk. Chunk boundaries are arbitrary, so an evidence quote spanning
 * several chunks labels all of them: each intersecting chunk carries part of the gold evidence.
 */
public final class GoldenSetMaterializer {

    public static final String HEADING_FILE = "golden-heading.jsonl";
    public static final String FIXED_FILE = "golden-fixed.jsonl";
    public static final String MANIFEST_FILE = "golden-manifest.json";

    private final Config config;
    private final DocumentParserRegistry parserRegistry;

    public GoldenSetMaterializer() {
        this(Config.defaults());
    }

    public GoldenSetMaterializer(Config config) {
        this(config, new DocumentParserRegistry());
    }

    public GoldenSetMaterializer(Config config, DocumentParserRegistry parserRegistry) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.parserRegistry = Objects.requireNonNull(parserRegistry, "parserRegistry must not be null");
    }

    public Config config() {
        return config;
    }

    /** Plans from a programmatic manifest; the recorded corpus hash is a canonical JSON hash. */
    public MaterializationResult plan(
            CorpusManifest corpus, Path corpusRoot, List<GoldenSeed> seeds) throws IOException {
        return plan(corpus, Hashing.sha256(StrictJson.write(corpus)), corpusRoot, seeds);
    }

    public MaterializationResult plan(
            CorpusManifest corpus,
            String corpusManifestSha256,
            Path corpusRoot,
            List<GoldenSeed> seeds) throws IOException {
        if (corpus == null) {
            throw new IllegalArgumentException("corpus must not be null");
        }
        if (seeds == null) {
            throw new IllegalArgumentException("seeds must not be null");
        }
        if (corpusManifestSha256 == null || !corpusManifestSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("corpusManifestSha256 must be 64 hexadecimal characters");
        }
        List<PageChunks> pages = chunkCorpus(corpus, corpusRoot);
        Map<String, PageChunks> pagesByUrl = new LinkedHashMap<>();
        for (PageChunks page : pages) {
            if (pagesByUrl.put(page.sourceUri(), page) != null) {
                throw new GoldenSetMaterializationException(
                        "duplicate corpus page URL '" + page.sourceUri() + "'");
            }
        }
        ChunkSets chunkSets = chunkSets(pages);
        List<GoldenExample> headingExamples = new ArrayList<>();
        List<GoldenExample> fixedExamples = new ArrayList<>();
        for (GoldenSeed seed : seeds) {
            if (!seed.answerable()) {
                requireUnanswerableSeed(seed);
                headingExamples.add(seed.toExample(List.of()));
                fixedExamples.add(seed.toExample(List.of()));
                continue;
            }
            if (seed.evidenceAnchors().isEmpty()) {
                headingExamples.add(seed.toExample(seed.goldChunkIds()));
                fixedExamples.add(seed.toExample(seed.goldChunkIds()));
                continue;
            }
            if (!seed.goldChunkIds().isEmpty()) {
                throw new GoldenSetMaterializationException(
                        "seed '" + seed.question() + "' must leave goldChunkIds empty when "
                                + "evidenceAnchors are supplied; IDs are derived from the corpus");
            }
            LinkedHashSet<String> headingIds = new LinkedHashSet<>();
            LinkedHashSet<String> fixedIds = new LinkedHashSet<>();
            for (GoldenSeed.EvidenceAnchor anchor : seed.evidenceAnchors()) {
                PageChunks page = pagesByUrl.get(anchor.sourceUri());
                if (page == null) {
                    throw new GoldenSetMaterializationException(
                            "evidence anchor source URI not found in corpus: '" + anchor.sourceUri()
                                    + "'");
                }
                headingIds.addAll(resolveHeading(anchor, page));
                fixedIds.addAll(resolveFixed(anchor, page));
            }
            headingExamples.add(seed.toExample(List.copyOf(headingIds)));
            fixedExamples.add(seed.toExample(List.copyOf(fixedIds)));
        }
        String headingJsonl = renderJsonl(headingExamples);
        String fixedJsonl = renderJsonl(fixedExamples);
        GoldenSetManifest manifest = new GoldenSetManifest(
                corpus.datasetVersion(),
                corpusManifestSha256.toLowerCase(java.util.Locale.ROOT),
                headingExamples.size(),
                projection(
                        HEADING_FILE,
                        headingJsonl,
                        DocumentChunker.STRATEGY,
                        config.headingChunking(),
                        config.headingIndexConfigHash(),
                        chunkSets.headingChunkIds().size()),
                projection(
                        FIXED_FILE,
                        fixedJsonl,
                        FixedSizeDocumentChunker.STRATEGY,
                        config.fixedChunking(),
                        config.fixedIndexConfigHash(),
                        chunkSets.fixedChunkIds().size()));
        return new MaterializationResult(
                List.copyOf(headingExamples),
                List.copyOf(fixedExamples),
                manifest,
                headingJsonl,
                fixedJsonl,
                renderManifest(manifest));
    }

    public MaterializationResult materialize(
            CorpusManifest corpus,
            String corpusManifestSha256,
            Path corpusRoot,
            List<GoldenSeed> seeds,
            Path outputDirectory) throws IOException {
        MaterializationResult result = plan(corpus, corpusManifestSha256, corpusRoot, seeds);
        Files.createDirectories(outputDirectory);
        write(outputDirectory.resolve(HEADING_FILE), result.headingJsonl());
        write(outputDirectory.resolve(FIXED_FILE), result.fixedJsonl());
        write(outputDirectory.resolve(MANIFEST_FILE), result.manifestJson());
        return result;
    }

    public MaterializationResult materialize(
            CorpusManifest corpus,
            Path corpusRoot,
            List<GoldenSeed> seeds,
            Path outputDirectory) throws IOException {
        return materialize(
                corpus,
                Hashing.sha256(StrictJson.write(corpus)),
                corpusRoot,
                seeds,
                outputDirectory);
    }

    /** Loads the manifest (full or small mode) and materializes from its raw-byte hash. */
    public MaterializationResult materialize(
            Path corpusManifestPath,
            Path corpusRoot,
            List<GoldenSeed> seeds,
            Path outputDirectory,
            ValidationMode mode) throws IOException {
        byte[] manifestBytes = Files.readAllBytes(corpusManifestPath);
        CorpusManifest corpus = new CorpusManifestLoader().parse(
                new String(manifestBytes, StandardCharsets.UTF_8), mode);
        return materialize(
                corpus,
                Hashing.sha256(manifestBytes),
                corpusRoot,
                seeds,
                outputDirectory);
    }

    /** Recomputes both projections' chunk IDs so stale golden IDs can be rejected. */
    public ChunkSets chunkIds(CorpusManifest corpus, Path corpusRoot) throws IOException {
        return chunkSets(chunkCorpus(corpus, corpusRoot));
    }

    public String renderJsonl(List<GoldenExample> examples) {
        StringBuilder jsonl = new StringBuilder();
        for (GoldenExample example : examples) {
            jsonl.append(StrictJson.write(example)).append('\n');
        }
        return jsonl.toString();
    }

    public String renderManifest(GoldenSetManifest manifest) {
        return StrictJson.writePretty(manifest) + "\n";
    }

    private List<PageChunks> chunkCorpus(CorpusManifest corpus, Path corpusRoot) throws IOException {
        if (corpusRoot == null) {
            throw new IllegalArgumentException("corpusRoot must not be null");
        }
        Path root = corpusRoot.toAbsolutePath().normalize();
        List<PageChunks> pages = new ArrayList<>();
        Set<String> files = new LinkedHashSet<>();
        for (CorpusManifest.Source source : corpus.sources()) {
            for (CorpusManifest.Page page : source.pages()) {
                if (!files.add(page.file())) {
                    throw new GoldenSetMaterializationException(
                            "duplicate corpus local filename '" + page.file() + "'");
                }
                Path file = root.resolve(page.file()).normalize();
                if (!file.startsWith(root)) {
                    throw new GoldenSetMaterializationException(
                            "corpus page escapes the corpus root: '" + page.file() + "'");
                }
                if (!Files.isRegularFile(file)) {
                    throw new GoldenSetMaterializationException(
                            "corpus file is missing: '" + page.file() + "'");
                }
                byte[] content = Files.readAllBytes(file);
                String actualSha256 = Hashing.sha256(content);
                if (!actualSha256.equalsIgnoreCase(page.sha256())) {
                    throw new GoldenSetMaterializationException(
                            "corpus checksum mismatch for '" + page.file() + "': expected "
                                    + page.sha256() + " but found " + actualSha256);
                }
                ParsedDocument parsed;
                try {
                    parsed = parserRegistry.parse(page.file(), null, content, page.url());
                } catch (IOException error) {
                    throw new IOException("Could not parse corpus file '" + page.file() + "'", error);
                }
                String documentId = DocumentIdentity.documentId(page.url());
                String headingVersionId = DocumentIdentity.versionId(
                        documentId, actualSha256, config.headingIndexConfigHash());
                String fixedVersionId = DocumentIdentity.versionId(
                        documentId, actualSha256, config.fixedIndexConfigHash());
                RawText rawText = buildRawText(parsed);
                NormalizedText normalized = normalizeWithMap(rawText.text(), page.url());

                List<DocumentChunkSpan> fixedSpans = new FixedSizeDocumentChunker(
                        config.fixedChunking()).chunkSpans(
                                rawText.text(),
                                new ChunkContext(
                                        documentId,
                                        fixedVersionId,
                                        page.url(),
                                        config.fixedIndexConfigHash()));
                List<DocumentChunk> fixedChunks = fixedSpans.stream()
                        .map(DocumentChunkSpan::chunk)
                        .toList();
                List<TextRange> fixedRanges = fixedSpans.stream()
                        .map(span -> normalized.canonicalRange(span.start(), span.end()))
                        .toList();

                List<DocumentChunk> headingChunks = new ArrayList<>();
                List<TextRange> headingRanges = new ArrayList<>();
                DocumentChunker headingChunker = new DocumentChunker(config.headingChunking());
                ChunkContext headingContext = new ChunkContext(
                        documentId,
                        headingVersionId,
                        page.url(),
                        config.headingIndexConfigHash());
                int headingChunkIndex = 0;
                for (RawSectionGroup group : rawText.groups()) {
                    if (group.rawOffset() < 0) {
                        continue;
                    }
                    List<DocumentChunkSpan> groupSpans = headingChunker.chunkSpans(
                            new ParsedDocument(parsed.title(), group.sections()),
                            headingContext,
                            headingChunkIndex);
                    for (DocumentChunkSpan span : groupSpans) {
                        headingChunks.add(span.chunk());
                        headingRanges.add(normalized.canonicalRange(
                                group.rawOffset() + span.start(),
                                group.rawOffset() + span.end()));
                    }
                    headingChunkIndex += groupSpans.size();
                }
                PageText pageText = new PageText(
                        normalized,
                        rawText.sections(),
                        headingRanges,
                        fixedRanges);
                pages.add(new PageChunks(page.url(), headingChunks, fixedChunks, pageText));
            }
        }
        return List.copyOf(pages);
    }

    private static ChunkSets chunkSets(List<PageChunks> pages) {
        Set<String> heading = new LinkedHashSet<>();
        Set<String> fixed = new LinkedHashSet<>();
        for (PageChunks page : pages) {
            page.headingChunks().forEach(chunk -> heading.add(chunk.chunkId()));
            page.fixedChunks().forEach(chunk -> fixed.add(chunk.chunkId()));
        }
        return new ChunkSets(Set.copyOf(heading), Set.copyOf(fixed));
    }

    private static List<String> resolveHeading(GoldenSeed.EvidenceAnchor anchor, PageChunks page) {
        return resolve(anchor, page, page.text().headingChunkRanges(), page.headingChunks(), "heading");
    }

    private static List<String> resolveFixed(GoldenSeed.EvidenceAnchor anchor, PageChunks page) {
        return resolve(anchor, page, page.text().fixedChunkRanges(), page.fixedChunks(), "fixed");
    }

    /**
     * Resolves an anchor by union coverage of source occurrence spans.
     *
     * <p>Scoped sections are merged into contiguous ranges in the normalized full text, so
     * evidence may cross a section boundary only when both sections are in scope. Every
     * non-overlapping source occurrence in those ranges is located first. Chunk boundaries are
     * arbitrary relative to authored evidence, so an occurrence may span several overlapping or
     * adjacent chunks; every intersecting chunk is gold, and only a real gap in their union (or
     * no intersecting chunk) fails.
     */
    private static List<String> resolve(
            GoldenSeed.EvidenceAnchor anchor,
            PageChunks page,
            List<TextRange> chunkRanges,
            List<DocumentChunk> chunks,
            String projection) {
        String evidence = EvidenceText.normalize(anchor.evidenceText());
        List<TextRange> occurrences = scopedOccurrences(anchor, page.text(), evidence);
        if (occurrences.size() != anchor.expectedMatchCount()) {
            throw new GoldenSetMaterializationException(
                    "evidence anchor expected " + anchor.expectedMatchCount() + " match(es) in '"
                            + anchor.sourceUri() + "' but found " + occurrences.size()
                            + " scoped occurrence(s)");
        }
        List<String> chunkIds = new ArrayList<>();
        for (TextRange occurrence : occurrences) {
            List<Integer> intersecting = intersectingChunks(occurrence, chunkRanges);
            if (intersecting.isEmpty()) {
                String message = projection.equals("fixed")
                        ? "evidence anchor crosses fixed chunk boundaries for '"
                        : "evidence anchor did not resolve in heading chunks for '";
                throw new GoldenSetMaterializationException(
                        message + anchor.sourceUri() + "' (expected "
                                + anchor.expectedMatchCount() + " match(es), found "
                                + occurrences.size() + " scoped occurrence(s); no chunk intersects "
                                + "occurrence [" + occurrence.start() + "," + occurrence.end()
                                + "))");
            }
            for (int index : intersecting) {
                String chunkId = chunks.get(index).chunkId();
                if (!chunkIds.contains(chunkId)) {
                    chunkIds.add(chunkId);
                }
            }
            verifyCoverage(anchor, occurrence, intersecting, chunkRanges, page.text(), projection);
        }
        return List.copyOf(chunkIds);
    }

    private static List<Integer> intersectingChunks(
            TextRange occurrence, List<TextRange> chunkRanges) {
        List<Integer> intersecting = new ArrayList<>();
        for (int index = 0; index < chunkRanges.size(); index++) {
            TextRange range = chunkRanges.get(index);
            if (range.start() < occurrence.end() && range.end() > occurrence.start()) {
                intersecting.add(index);
            }
        }
        return intersecting;
    }

    /** Verifies the union of intersecting ranges covers the occurrence, bridging only whitespace. */
    private static void verifyCoverage(
            GoldenSeed.EvidenceAnchor anchor,
            TextRange occurrence,
            List<Integer> intersecting,
            List<TextRange> chunkRanges,
            PageText text,
            String projection) {
        List<Integer> ordered = new ArrayList<>(intersecting);
        ordered.sort((left, right) -> Integer.compare(
                chunkRanges.get(left).start(), chunkRanges.get(right).start()));
        int coveredUntil = occurrence.start();
        for (int index : ordered) {
            TextRange range = chunkRanges.get(index);
            if (range.start() > coveredUntil) {
                if (!isIgnorableGap(text.canonicalText(), coveredUntil, range.start())) {
                    throw coverageGap(anchor, occurrence, projection, coveredUntil, range.start());
                }
                coveredUntil = range.start();
            }
            if (range.end() > coveredUntil) {
                coveredUntil = range.end();
            }
            if (coveredUntil >= occurrence.end()) {
                return;
            }
        }
        if (coveredUntil < occurrence.end()
                && !isIgnorableGap(text.canonicalText(), coveredUntil, occurrence.end())) {
            throw coverageGap(anchor, occurrence, projection, coveredUntil, occurrence.end());
        }
    }

    private static boolean isIgnorableGap(String text, int start, int end) {
        for (int index = start; index < end; index++) {
            if (text.charAt(index) != ' ') {
                return false;
            }
        }
        return true;
    }

    private static GoldenSetMaterializationException coverageGap(
            GoldenSeed.EvidenceAnchor anchor,
            TextRange occurrence,
            String projection,
            int gapStart,
            int gapEnd) {
        return new GoldenSetMaterializationException(
                "evidence anchor has incomplete " + projection + " chunk coverage for '"
                        + anchor.sourceUri() + "' (expected " + anchor.expectedMatchCount()
                        + " match(es); occurrence [" + occurrence.start() + "," + occurrence.end()
                        + ") has a gap at [" + gapStart + "," + gapEnd + "))");
    }

    private static List<TextRange> scopedOccurrences(
            GoldenSeed.EvidenceAnchor anchor, PageText text, String evidence) {
        if (evidence.isEmpty()) {
            return List.of();
        }
        List<TextRange> occurrences = new ArrayList<>();
        for (TextRange range : scopedRanges(anchor, text)) {
            int from = range.start();
            while (from <= range.end() - evidence.length()) {
                int found = text.canonicalText().indexOf(evidence, from);
                if (found < 0 || found + evidence.length() > range.end()) {
                    break;
                }
                occurrences.add(new TextRange(found, found + evidence.length()));
                from = found + evidence.length();
            }
        }
        return List.copyOf(occurrences);
    }

    /** Merges adjacent in-scope sections so evidence can span their joining space. */
    private static List<TextRange> scopedRanges(
            GoldenSeed.EvidenceAnchor anchor, PageText text) {
        List<TextRange> ranges = new ArrayList<>();
        TextRange current = null;
        for (SectionSpan section : text.sections()) {
            if (!inScope(anchor, section.section())) {
                if (current != null) {
                    ranges.add(current);
                    current = null;
                }
                continue;
            }
            TextRange sectionRange = text.canonicalRange(
                    section.range().start(), section.range().end());
            current = current == null
                    ? sectionRange
                    : new TextRange(current.start(), sectionRange.end());
        }
        if (current != null) {
            ranges.add(current);
        }
        return List.copyOf(ranges);
    }

    private static boolean inScope(GoldenSeed.EvidenceAnchor anchor, ParsedDocument.Section section) {
        if (anchor.headingPath() != null
                && !displayPath(section.headingPath()).equals(anchor.headingPath())) {
            return false;
        }
        return anchor.page() == null || anchor.page().equals(section.pageNumber());
    }

    private static List<String> displayPath(List<String> headingPath) {
        return headingPath.stream().filter(value -> !value.isBlank()).toList();
    }

    private static void requireUnanswerableSeed(GoldenSeed seed) {
        if (seed.goldAnswer() != null || !seed.goldChunkIds().isEmpty()
                || !seed.evidenceAnchors().isEmpty()) {
            throw new GoldenSetMaterializationException(
                    "unanswerable seed '" + seed.question()
                            + "' must not carry a gold answer, gold chunk IDs, or evidence anchors");
        }
    }

    private static GoldenSetManifest.Projection projection(
            String file,
            String jsonl,
            String strategy,
            ChunkingConfig chunking,
            String indexConfigHash,
            int chunkCount) {
        String configSha256 = Hashing.sha256(String.join(
                "|",
                DocumentParserRegistry.PARSER_VERSION,
                strategy,
                Integer.toString(chunking.maxTokens()),
                Integer.toString(chunking.overlapTokens()),
                indexConfigHash));
        return new GoldenSetManifest.Projection(
                file,
                Hashing.sha256(jsonl),
                DocumentParserRegistry.PARSER_VERSION,
                strategy,
                chunking.maxTokens(),
                chunking.overlapTokens(),
                indexConfigHash,
                configSha256,
                chunkCount);
    }

    private static void write(Path path, String content) throws IOException {
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private static RawText buildRawText(ParsedDocument document) {
        StringBuilder raw = new StringBuilder();
        List<SectionSpan> sections = new ArrayList<>();
        List<RawSectionGroup> groups = new ArrayList<>();
        GroupKey currentKey = null;
        List<ParsedDocument.Section> groupSections = new ArrayList<>();
        int groupOffset = -1;
        for (ParsedDocument.Section section : document.sections()) {
            GroupKey key = GroupKey.of(section);
            if (currentKey != null && !currentKey.equals(key)) {
                groups.add(new RawSectionGroup(currentKey, List.copyOf(groupSections), groupOffset));
                groupSections = new ArrayList<>();
                groupOffset = -1;
            }
            currentKey = key;
            groupSections.add(section);
            if (section.text() != null && !section.text().isBlank()) {
                String stripped = section.text().strip();
                if (!raw.isEmpty()) {
                    raw.append("\n\n");
                }
                int start = raw.length();
                raw.append(stripped);
                sections.add(new SectionSpan(section, new TextRange(start, raw.length())));
                if (groupOffset < 0) {
                    groupOffset = start;
                }
            }
        }
        if (currentKey != null) {
            groups.add(new RawSectionGroup(currentKey, List.copyOf(groupSections), groupOffset));
        }
        return new RawText(raw.toString(), List.copyOf(sections), List.copyOf(groups));
    }

    /**
     * Builds the canonical text with an explicit raw-offset map. The canonical form is verified
     * against EvidenceText.normalize; an unsafe map fails instead of silently mislabeling.
     */
    private static NormalizedText normalizeWithMap(String raw, String sourceUri) {
        int[] collapsedOffsets = new int[raw.length() + 1];
        StringBuilder collapsed = new StringBuilder();
        boolean alreadyNormalized = Normalizer.isNormalized(raw, Normalizer.Form.NFKC);
        boolean whitespace = false;
        for (int index = 0; index < raw.length(); index++) {
            String normalizedChar = alreadyNormalized
                    ? String.valueOf(raw.charAt(index))
                    : Normalizer.normalize(String.valueOf(raw.charAt(index)), Normalizer.Form.NFKC);
            for (int offset = 0; offset < normalizedChar.length(); offset++) {
                char character = normalizedChar.charAt(offset);
                if (isJavaWhitespace(character)) {
                    if (!whitespace) {
                        collapsed.append(' ');
                        whitespace = true;
                    }
                } else {
                    collapsed.append(character);
                    whitespace = false;
                }
            }
            collapsedOffsets[index + 1] = collapsed.length();
        }
        int start = 0;
        int end = collapsed.length();
        while (start < end && collapsed.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && collapsed.charAt(end - 1) <= ' ') {
            end--;
        }
        String canonical = collapsed.substring(start, end);
        if (!canonical.equals(EvidenceText.normalize(raw))) {
            throw new GoldenSetMaterializationException(
                    "could not build a safe normalization offset map for '" + sourceUri + "'");
        }
        int[] rawToCanonical = new int[raw.length() + 1];
        for (int index = 0; index <= raw.length(); index++) {
            int mapped = collapsedOffsets[index] - start;
            rawToCanonical[index] = Math.max(0, Math.min(canonical.length(), mapped));
        }
        return new NormalizedText(canonical, rawToCanonical);
    }

    /** Matches the default Java regex \s class used by EvidenceText.normalize. */
    private static boolean isJavaWhitespace(char character) {
        return character == ' ' || character == '\t' || character == '\n'
                || character == '\u000B' || character == '\f' || character == '\r';
    }

    private record RawSectionGroup(
            GroupKey key, List<ParsedDocument.Section> sections, int rawOffset) {
    }

    private record RawText(
            String text,
            List<SectionSpan> sections,
            List<RawSectionGroup> groups) {
    }

    private record NormalizedText(String text, int[] rawToCanonical) {

        TextRange canonicalRange(int rawStart, int rawEnd) {
            if (rawStart < 0 || rawEnd < rawStart || rawEnd >= rawToCanonical.length) {
                throw new GoldenSetMaterializationException(
                        "chunk span [" + rawStart + "," + rawEnd
                                + ") is outside the normalized source text");
            }
            return new TextRange(rawToCanonical[rawStart], rawToCanonical[rawEnd]);
        }
    }

    private record GroupKey(List<String> headingPath, Integer pageNumber) {

        static GroupKey of(ParsedDocument.Section section) {
            return new GroupKey(section.headingPath(), section.pageNumber());
        }
    }

    private record TextRange(int start, int end) {
    }

    private record SectionSpan(ParsedDocument.Section section, TextRange range) {
    }

    private record PageText(
            NormalizedText normalized,
            List<SectionSpan> sections,
            List<TextRange> headingChunkRanges,
            List<TextRange> fixedChunkRanges) {

        String canonicalText() {
            return normalized.text();
        }

        TextRange canonicalRange(int rawStart, int rawEnd) {
            return normalized.canonicalRange(rawStart, rawEnd);
        }
    }

    private record PageChunks(
            String sourceUri,
            List<DocumentChunk> headingChunks,
            List<DocumentChunk> fixedChunks,
            PageText text) {
    }

    /** Chunking and index-config inputs for both projections. */
    public record Config(
            ChunkingConfig headingChunking,
            ChunkingConfig fixedChunking,
            String headingIndexConfigHash,
            String fixedIndexConfigHash) {

        public Config {
            if (headingChunking == null || fixedChunking == null) {
                throw new IllegalArgumentException("chunking configs must not be null");
            }
            if (headingIndexConfigHash == null || headingIndexConfigHash.isBlank()) {
                throw new IllegalArgumentException("headingIndexConfigHash must not be blank");
            }
            if (fixedIndexConfigHash == null || fixedIndexConfigHash.isBlank()) {
                throw new IllegalArgumentException("fixedIndexConfigHash must not be blank");
            }
        }

        public static Config defaults() {
            RagProperties properties = new RagProperties(
                    new RagProperties.Storage("./data/documents"),
                    new RagProperties.Chunking(
                            ChunkingConfig.DEFAULT_MAX_TOKENS,
                            ChunkingConfig.DEFAULT_OVERLAP_TOKENS),
                    new RagProperties.Embedding("text-embedding-3-small", 1536),
                    new RagProperties.Qdrant("http://localhost:6333", "document_chunks_v1"),
                    new RagProperties.Upload(26214400),
                    new RagProperties.Ingestion(4, 100));
            return new Config(
                    ChunkingConfig.defaults(),
                    ChunkingConfig.defaults(),
                    IndexConfig.hashFor(properties, DocumentChunker.STRATEGY),
                    IndexConfig.hashFor(properties, FixedSizeDocumentChunker.STRATEGY));
        }
    }

    public record MaterializationResult(
            List<GoldenExample> headingExamples,
            List<GoldenExample> fixedExamples,
            GoldenSetManifest manifest,
            String headingJsonl,
            String fixedJsonl,
            String manifestJson) {
    }

    public record ChunkSets(Set<String> headingChunkIds, Set<String> fixedChunkIds) {
    }
}