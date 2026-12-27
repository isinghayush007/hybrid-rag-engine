package io.github.isinghayush007.hybridrag.evaluation;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * One authored golden-set seed: the five logical golden fields plus evidence anchors.
 *
 * <p>Anchors point at exact evidence in the pinned corpus. The materializer resolves them to the
 * heading-aware and fixed-size chunk IDs used in the two golden projections.
 */
public record GoldenSeed(
        String question,
        String goldAnswer,
        List<String> goldChunkIds,
        String category,
        boolean answerable,
        List<EvidenceAnchor> evidenceAnchors) {

    public GoldenSeed {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("category must not be blank");
        }
        question = question.trim();
        category = category.trim();
        goldChunkIds = goldChunkIds == null
                ? List.of()
                : List.copyOf(new LinkedHashSet<>(goldChunkIds));
        evidenceAnchors = evidenceAnchors == null ? List.of() : List.copyOf(evidenceAnchors);
    }

    public GoldenExample toExample(List<String> resolvedChunkIds) {
        return new GoldenExample(question, goldAnswer, resolvedChunkIds, category, answerable);
    }

    /**
     * Exact evidence location. {@code headingPath} and {@code page} are optional narrowing hints;
     * {@code expectedMatchCount} is the number of occurrences the evidence must have in the source
     * document so an accidentally repeated phrase cannot become an ambiguous label.
     */
    public record EvidenceAnchor(
            String sourceUri,
            List<String> headingPath,
            Integer page,
            String evidenceText,
            int expectedMatchCount) {

        public EvidenceAnchor {
            if (sourceUri == null || sourceUri.isBlank()) {
                throw new IllegalArgumentException("anchor sourceUri must not be blank");
            }
            if (evidenceText == null || evidenceText.isBlank()) {
                throw new IllegalArgumentException("anchor evidenceText must not be blank");
            }
            if (page != null && page < 1) {
                throw new IllegalArgumentException("anchor page must be positive");
            }
            if (expectedMatchCount < 1) {
                throw new IllegalArgumentException("anchor expectedMatchCount must be positive");
            }
            sourceUri = sourceUri.trim();
            headingPath = headingPath == null || headingPath.isEmpty()
                    ? null
                    : List.copyOf(headingPath);
        }
    }
}