package io.github.isinghayush007.hybridrag.evaluation;

import java.text.Normalizer;

/**
 * Normalization for evidence containment checks.
 *
 * <p>Unicode compatibility normalization and whitespace collapsing absorb parser formatting
 * differences without making matching case-insensitive: the evidence remains exact text.
 */
final class EvidenceText {

    private EvidenceText() {
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        return normalized.replaceAll("\\s+", " ").trim();
    }

    /** Non-overlapping occurrence count; both arguments must already be normalized. */
    static int countOccurrences(String haystack, String needle) {
        if (haystack.isEmpty() || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int from = 0;
        while ((from = haystack.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }
}