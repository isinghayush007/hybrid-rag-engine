package io.github.isinghayush007.hybridrag.evaluation;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * One golden-set question.
 *
 * <p>{@code goldAnswer} is nullable because some questions only have gold chunk IDs. An
 * unanswerable question normally has no gold answer and no gold chunk IDs. Gold chunk IDs are
 * kept in declaration order and duplicates are collapsed.
 */
public record GoldenExample(
        String question,
        String goldAnswer,
        List<String> goldChunkIds,
        String category,
        boolean answerable) {

    public GoldenExample {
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
    }
}