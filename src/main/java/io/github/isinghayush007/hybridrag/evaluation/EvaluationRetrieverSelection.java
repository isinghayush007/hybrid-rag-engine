package io.github.isinghayush007.hybridrag.evaluation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ordered set of retrieval modes selected for a run. The command-line names are deliberately
 * shorter than the {@link RetrievalMode} IDs.
 */
public record EvaluationRetrieverSelection(List<RetrievalMode> modes) {

    public EvaluationRetrieverSelection {
        if (modes == null || modes.isEmpty()) {
            throw new IllegalArgumentException("At least one retriever must be selected");
        }
        modes = List.copyOf(new LinkedHashSet<>(modes));
    }

    public static EvaluationRetrieverSelection parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Retriever selection must not be blank");
        }
        List<RetrievalMode> modes = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String token : value.split(",")) {
            String name = token.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            if (!seen.add(name)) {
                throw new IllegalArgumentException("Duplicate retriever '" + name + "'");
            }
            modes.add(mode(name));
        }
        if (modes.isEmpty()) {
            throw new IllegalArgumentException("At least one retriever must be selected");
        }
        return new EvaluationRetrieverSelection(modes);
    }

    public static EvaluationRetrieverSelection from(EvaluationProperties properties) {
        return parse(properties.retrievers());
    }

    public boolean includes(RetrievalMode mode) {
        return modes.contains(mode);
    }

    public boolean requiresEmbeddings() {
        return modes.stream().anyMatch(mode -> mode != RetrievalMode.BM25_ONLY);
    }

    public boolean requiresRerank() {
        return modes.contains(RetrievalMode.HYBRID_RRF_RERANK);
    }

    public boolean requiresExactBaseline() {
        return requiresEmbeddings();
    }

    public boolean requiresBaselineIndex() {
        return modes.contains(RetrievalMode.FIXED_SIZE_BASELINE);
    }

    private static RetrievalMode mode(String name) {
        return switch (name) {
            case "bm25", "bm25-only", "sparse" -> RetrievalMode.BM25_ONLY;
            case "dense", "dense-only", "vector" -> RetrievalMode.DENSE_ONLY;
            case "hybrid", "hybrid-rrf", "rrf" -> RetrievalMode.HYBRID_RRF;
            case "hybrid-rerank", "hybrid-rrf-rerank", "rerank" ->
                    RetrievalMode.HYBRID_RRF_RERANK;
            case "fixed-hybrid", "fixed", "fixed-size-baseline", "baseline" ->
                    RetrievalMode.FIXED_SIZE_BASELINE;
            default -> throw new IllegalArgumentException(
                    "Unknown retriever '" + name + "' (expected bm25,dense,hybrid,hybrid-rerank,"
                            + "fixed-hybrid)");
        };
    }
}