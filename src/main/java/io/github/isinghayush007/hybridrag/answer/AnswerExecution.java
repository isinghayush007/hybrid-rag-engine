package io.github.isinghayush007.hybridrag.answer;

import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import java.util.List;

/**
 * One answer-path execution, instrumented for offline evaluation.
 *
 * <p>{@code retrievedChunkIds} is the hybrid retrieval (RRF) ranking truncated to the metric
 * depth of 10, independent of the reranked top-N context used for generation.
 * {@code contextPassages} contains the exact source blocks rendered into the answer prompt, so
 * it is empty when no generation call was made. Token counts and call counts include citation
 * repair; {@code answerModel} is the model reported by the final generation call.
 */
public record AnswerExecution(
        AskResponse response,
        List<String> retrievedChunkIds,
        List<String> contextPassages,
        String answerModel,
        long inputTokens,
        long outputTokens,
        int generationCalls,
        int rerankCalls,
        List<String> degraded) {

    public AnswerExecution {
        if (response == null) {
            throw new IllegalArgumentException("response must not be null");
        }
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
        if (generationCalls < 0 || rerankCalls < 0) {
            throw new IllegalArgumentException("call counts must not be negative");
        }
        retrievedChunkIds = retrievedChunkIds == null ? List.of() : List.copyOf(retrievedChunkIds);
        contextPassages = contextPassages == null ? List.of() : List.copyOf(contextPassages);
        degraded = degraded == null ? List.of() : List.copyOf(degraded);
    }

    /** Alias for callers that name the depth-10 retrieval ranking explicitly. */
    public List<String> retrievalChunkIds() {
        return retrievedChunkIds;
    }
}