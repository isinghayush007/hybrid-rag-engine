package io.github.isinghayush007.hybridrag.retrieval;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ReciprocalRankFusion {

    private static final int DEFAULT_K = 60;
    private static final int DEFAULT_LIMIT = 20;

    public List<FusedChunk> fuse(List<List<String>> rankedChunkIds) {
        return fuse(rankedChunkIds, DEFAULT_K, DEFAULT_LIMIT);
    }

    public List<FusedChunk> fuse(List<List<String>> rankedChunkIds, int k, int limit) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be >= 1");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be >= 1");
        }
        if (rankedChunkIds == null || rankedChunkIds.isEmpty()) {
            return List.of();
        }

        Map<String, Double> scores = new HashMap<>();
        for (List<String> ranking : rankedChunkIds) {
            if (ranking == null) {
                continue;
            }
            for (int index = 0; index < ranking.size(); index++) {
                String chunkId = ranking.get(index);
                if (chunkId == null) {
                    throw new IllegalArgumentException("chunkId must not be null");
                }
                scores.merge(chunkId, 1.0 / (k + index + 1), Double::sum);
            }
        }

        return scores.entrySet().stream()
                .map(entry -> new FusedChunk(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingDouble(FusedChunk::score).reversed()
                        .thenComparing(FusedChunk::chunkId))
                .limit(limit)
                .toList();
    }
}