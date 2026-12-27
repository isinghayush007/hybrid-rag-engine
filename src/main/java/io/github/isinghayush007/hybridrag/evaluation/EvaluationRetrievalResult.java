package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Retrieval outcomes for all five evaluation modes for one question.
 *
 * <p>Exact dense search is captured separately so the later report runner can compute HNSW recall
 * against brute-force Qdrant search. Exact-search failure never hides the mode results.
 */
public record EvaluationRetrievalResult(
        String question,
        List<String> exactChunkIds,
        long exactLatencyMs,
        String exactError,
        Map<RetrievalMode, ModeRetrievalResult> modes) {

    public EvaluationRetrievalResult {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (exactLatencyMs < 0) {
            throw new IllegalArgumentException("exactLatencyMs must not be negative");
        }
        exactChunkIds = exactChunkIds == null ? List.of() : List.copyOf(exactChunkIds);
        Map<RetrievalMode, ModeRetrievalResult> ordered = new LinkedHashMap<>();
        if (modes != null) {
            for (RetrievalMode mode : RetrievalMode.values()) {
                ModeRetrievalResult result = modes.get(mode);
                if (result != null) {
                    ordered.put(mode, result);
                }
            }
        }
        modes = Collections.unmodifiableMap(ordered);
    }

    public ModeRetrievalResult mode(RetrievalMode mode) {
        return modes.get(mode);
    }

    public Map<RetrievalMode, ModeRetrievalResult> modeResults() {
        return modes;
    }

    public List<String> rankedChunkIds(RetrievalMode mode) {
        ModeRetrievalResult result = modes.get(mode);
        return result == null ? List.of() : result.chunkIds();
    }

    public long latencyMs(RetrievalMode mode) {
        ModeRetrievalResult result = modes.get(mode);
        return result == null ? 0L : result.latencyMs();
    }

    public List<String> degraded(RetrievalMode mode) {
        ModeRetrievalResult result = modes.get(mode);
        return result == null ? List.of() : result.degraded();
    }

    public String error(RetrievalMode mode) {
        ModeRetrievalResult result = modes.get(mode);
        return result == null ? null : result.error();
    }

    public Map<RetrievalMode, List<String>> rankedChunkIds() {
        Map<RetrievalMode, List<String>> values = new EnumMap<>(RetrievalMode.class);
        modes.forEach((mode, result) -> values.put(mode, result.chunkIds()));
        return Collections.unmodifiableMap(values);
    }

    public Map<RetrievalMode, Long> latencies() {
        Map<RetrievalMode, Long> values = new EnumMap<>(RetrievalMode.class);
        modes.forEach((mode, result) -> values.put(mode, result.latencyMs()));
        return Collections.unmodifiableMap(values);
    }

    public Map<RetrievalMode, List<String>> degradations() {
        Map<RetrievalMode, List<String>> values = new EnumMap<>(RetrievalMode.class);
        modes.forEach((mode, result) -> values.put(mode, result.degraded()));
        return Collections.unmodifiableMap(values);
    }

    public Map<RetrievalMode, String> errors() {
        Map<RetrievalMode, String> values = new EnumMap<>(RetrievalMode.class);
        modes.forEach((mode, result) -> {
            if (result.error() != null) {
                values.put(mode, result.error());
            }
        });
        return Collections.unmodifiableMap(values);
    }
}