package io.github.isinghayush007.hybridrag.evaluation;

import java.util.List;

/** One mode's outcome for one question: ranked chunk IDs, latency, degradation, or error. */
public record ModeRetrievalResult(
        List<String> chunkIds,
        long latencyMs,
        List<String> degraded,
        String error) {

    public ModeRetrievalResult {
        if (latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must not be negative");
        }
        chunkIds = chunkIds == null ? List.of() : List.copyOf(chunkIds);
        degraded = degraded == null ? List.of() : List.copyOf(degraded);
    }

    public static ModeRetrievalResult success(
            List<String> chunkIds, long latencyMs, List<String> degraded) {
        return new ModeRetrievalResult(chunkIds, latencyMs, degraded, null);
    }

    public static ModeRetrievalResult failure(long latencyMs, String error) {
        return new ModeRetrievalResult(List.of(), latencyMs, List.of(), error);
    }

    public List<String> rankedChunkIds() {
        return chunkIds;
    }

    public boolean successful() {
        return error == null;
    }
}