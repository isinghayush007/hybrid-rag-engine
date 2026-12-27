package io.github.isinghayush007.hybridrag.answer;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Validates that an answer cites only retrieved chunks and cites enough of its sentences. */
@Component
public class CitationValidator {

    private static final Pattern CITATION =
            Pattern.compile("\\[([A-Za-z0-9][A-Za-z0-9._:-]{0,127})]");
    private static final Pattern LIST_MARKER =
            Pattern.compile("(?m)^\\s*(?:\\d+[.)]|[-*+])\\s+");
    private static final Pattern HEADING_MARKER = Pattern.compile("(?m)^\\s*#{1,6}\\s+");
    private static final Pattern ABBREVIATION = Pattern.compile(
            "\\b(?:e\\.g|i\\.e|etc|vs|cf|dr|mr|mrs|ms|prof|fig|no|u\\.s|u\\.k|a\\.m|p\\.m)\\.",
            Pattern.CASE_INSENSITIVE);
    private static final char PROTECTED_DOT = '';

    public ValidationResult validate(String answer, Set<String> retrievedChunkIds, double coverageThreshold) {
        if (answer == null || answer.isBlank()) {
            return ValidationResult.invalid("Answer was empty");
        }
        Set<String> availableIds = retrievedChunkIds == null ? Set.of() : retrievedChunkIds;
        Set<String> citedIds = citations(answer);
        if (citedIds.isEmpty()) {
            return ValidationResult.invalid("Answer did not contain any chunk citations");
        }
        List<String> unknownIds = citedIds.stream()
                .filter(id -> !availableIds.contains(id))
                .toList();
        if (!unknownIds.isEmpty()) {
            return ValidationResult.invalid(
                    "Answer cited chunks that were not retrieved: " + String.join(", ", unknownIds));
        }
        double coverage = coverage(answer);
        if (coverage < coverageThreshold) {
            return ValidationResult.invalid(String.format(
                    Locale.ROOT,
                    "Citation coverage %.2f was below the required %.2f",
                    coverage,
                    coverageThreshold));
        }
        return ValidationResult.valid(citedIds, coverage);
    }

    Set<String> citations(String answer) {
        return CITATION.matcher(answer).results()
                .map(result -> result.group(1))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    double coverage(String answer) {
        List<String> sentences = sentences(answer);
        if (sentences.isEmpty()) {
            return 0.0;
        }
        long citedSentences = sentences.stream()
                .filter(sentence -> CITATION.matcher(sentence).find())
                .count();
        return (double) citedSentences / sentences.size();
    }

    private List<String> sentences(String answer) {
        String normalized = normalizeForCoverage(answer);
        BreakIterator boundaries = BreakIterator.getSentenceInstance(Locale.ROOT);
        boundaries.setText(normalized);
        List<String> sentences = new ArrayList<>();
        int start = boundaries.first();
        for (int end = boundaries.next(); end != BreakIterator.DONE; end = boundaries.next()) {
            String sentence = normalized.substring(start, end)
                    .replace(PROTECTED_DOT, '.')
                    .trim();
            start = end;
            if (sentence.isEmpty()) {
                continue;
            }
            if (isCitationOnly(sentence) && !sentences.isEmpty()) {
                int last = sentences.size() - 1;
                sentences.set(last, sentences.get(last) + " " + sentence);
            } else {
                sentences.add(sentence);
            }
        }
        return sentences;
    }

    private String normalizeForCoverage(String answer) {
        String normalized = LIST_MARKER.matcher(answer).replaceAll("");
        normalized = HEADING_MARKER.matcher(normalized).replaceAll("");
        normalized = ABBREVIATION.matcher(normalized)
                .replaceAll(match -> match.group().replace('.', PROTECTED_DOT));
        return normalized.replace('\r', ' ').replace('\n', ' ');
    }

    private boolean isCitationOnly(String sentence) {
        return !sentence.isBlank() && CITATION.matcher(sentence).replaceAll("").trim().isEmpty();
    }

    public record ValidationResult(
            boolean valid,
            Set<String> citedChunkIds,
            double coverage,
            String error) {

        public ValidationResult {
            citedChunkIds = citedChunkIds == null
                    ? Set.of()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(citedChunkIds));
        }

        static ValidationResult valid(Set<String> citedChunkIds, double coverage) {
            return new ValidationResult(true, citedChunkIds, coverage, null);
        }

        static ValidationResult invalid(String error) {
            return new ValidationResult(false, Set.of(), 0.0, error);
        }
    }
}