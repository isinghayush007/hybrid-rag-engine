package io.github.isinghayush007.hybridrag.answer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AnswerModels {

    public static final String ANSWERED = "ANSWERED";
    public static final String ABSTAINED = "ABSTAINED";
    public static final String INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE";
    public static final String INVALID_CITATIONS = "INVALID_CITATIONS";

    private AnswerModels() {
    }

    public record AskRequest(
            @NotBlank(message = "question must not be blank")
            @Size(max = 4000, message = "question must be at most 4000 characters")
            String question) {
    }

    public record AskResponse(
            String status,
            String answer,
            String abstentionReason,
            List<Citation> citations,
            List<String> degraded,
            ModelIds models,
            String traceId) {

        public AskResponse {
            citations = citations == null ? List.of() : List.copyOf(citations);
            degraded = degraded == null ? List.of() : List.copyOf(degraded);
        }
    }

    public record Citation(
            String chunkId,
            String documentId,
            String versionId,
            String sourceUri,
            List<String> headingPath,
            Integer pageNumber,
            int rank,
            double retrievalScore,
            Double rerankScore) {

        public Citation {
            headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
        }
    }

    public record ModelIds(String embedding, String rerank, String answer) {
    }
}