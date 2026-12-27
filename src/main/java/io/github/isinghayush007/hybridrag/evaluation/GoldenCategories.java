package io.github.isinghayush007.hybridrag.evaluation;

import java.util.Locale;

/** Canonical golden-set category names and the design's distribution groups. */
final class GoldenCategories {

    static final String DIRECT_FACTUAL = "direct-factual";
    static final String MULTI_SECTION = "multi-section";
    static final String MULTI_DOCUMENT = "multi-document";
    static final String EXACT_IDENTIFIER = "exact-identifier";
    static final String UNANSWERABLE = "unanswerable";

    private GoldenCategories() {
    }

    enum Group {
        DIRECT_FACTUAL,
        MULTI_SECTION,
        EXACT_IDENTIFIER,
        UNANSWERABLE,
        OTHER
    }

    static Group group(String category) {
        if (category == null) {
            return Group.OTHER;
        }
        String normalized = category.trim().toLowerCase(Locale.ROOT)
                .replace('_', '-')
                .replace(' ', '-');
        return switch (normalized) {
            case "direct-factual", "direct-fact", "factoid" -> Group.DIRECT_FACTUAL;
            case "multi-section", "multi-document", "multi-section-or-multi-document" ->
                    Group.MULTI_SECTION;
            case "exact-identifier", "exact-identifiers", "exact-identifier-config-error",
                    "exact-config-error", "identifier-config-error" ->
                    Group.EXACT_IDENTIFIER;
            case "unanswerable" -> Group.UNANSWERABLE;
            default -> Group.OTHER;
        };
    }

    static boolean isMultiSection(String category) {
        return group(category) == Group.MULTI_SECTION;
    }

    static boolean isUnanswerable(String category) {
        return group(category) == Group.UNANSWERABLE;
    }
}