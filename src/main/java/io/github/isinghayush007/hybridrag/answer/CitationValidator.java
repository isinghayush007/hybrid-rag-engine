package io.github.isinghayush007.hybridrag.answer;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Validates that an answer cites only retrieved chunks and cites enough of its sentences. */
@Component
public class CitationValidator {

    private static final Pattern CITATION =
            Pattern.compile("\\[([A-Za-z0-9][A-Za-z0-9._:-]{0,127})]");
    private static final Pattern SENTENCE = Pattern.compile("[^.!?]+[.!?]+|[^.!?]+$");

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
        List<String> sentences = answer.lines()
                .flatMap(line -> SENTENCE.matcher(line).results().map(MatchResult::group))
                .map(String::trim)
                .filter(sentence -> !sentence.isEmpty())
                .toList();
        if (sentences.isEmpty()) {
            return 0.0;
        }
        long citedSentences = sentences.stream()
                .filter(sentence -> CITATION.matcher(sentence).find())
                .count();
        return (double) citedSentences / sentences.size();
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