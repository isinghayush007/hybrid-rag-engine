package io.github.isinghayush007.hybridrag.answer;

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

    private static final String CITATION_PATTERN = "\\[[A-Za-z0-9][A-Za-z0-9._:-]{0,127}]";
    private static final Pattern CITATION =
            Pattern.compile("\\[([A-Za-z0-9][A-Za-z0-9._:-]{0,127})]");
    private static final Pattern LIST_ITEM =
            Pattern.compile("^\\s*(?:\\d+[.)]|[-*+])\\s+.*");
    private static final Pattern LIST_MARKER = Pattern.compile("^\\s*(?:\\d+[.)]|[-*+])\\s+");
    private static final Pattern HEADING_LINE = Pattern.compile("^\\s*#{1,6}\\s+.*");
    private static final Pattern INLINE_ABBREVIATION = Pattern.compile(
            "\\b(?:e\\.g|i\\.e|cf|vs|dr|mr|mrs|ms|prof|fig|no|st|jr|u\\.s|u\\.k|a\\.m|p\\.m)\\.",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_CITATIONS =
            Pattern.compile("([.!?])\\s*((?:" + CITATION_PATTERN + "\\s*)+)");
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
            return ValidationResult.invalid(
                    String.format(
                            Locale.ROOT,
                            "Citation coverage %.2f was below the required %.2f",
                            coverage,
                            coverageThreshold),
                    coverage);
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
        List<String> units = coverageUnits(answer);
        return units.stream()
                .flatMap(unit -> splitSentences(unit).stream())
                .map(sentence -> sentence.replace(PROTECTED_DOT, '.'))
                .filter(this::hasClaim)
                .toList();
    }

    private List<String> coverageUnits(String answer) {
        List<String> units = new ArrayList<>();
        boolean previousWasListItem = false;
        for (String rawLine : answer.lines().toList()) {
            String line = rawLine.trim();
            if (line.isEmpty() || HEADING_LINE.matcher(line).matches()) {
                continue;
            }
            boolean listItem = LIST_ITEM.matcher(line).matches();
            String content = LIST_MARKER.matcher(line).replaceFirst("").trim();
            if (content.isEmpty()) {
                continue;
            }
            if (isCitationOnly(content)) {
                appendToLast(units, content);
                continue;
            }
            if (units.isEmpty()
                    || listItem
                    || previousWasListItem
                    || startsNewUnit(units.getLast(), content)) {
                units.add(content);
            } else {
                appendToLast(units, content);
            }
            previousWasListItem = listItem;
        }
        return units;
    }

    private List<String> splitSentences(String unit) {
        String prepared = protectInlineAbbreviations(normalizeCitations(unit));
        List<String> sentences = new ArrayList<>();
        int start = 0;
        int index = 0;
        while (index < prepared.length()) {
            char current = prepared.charAt(index);
            if (current != '.' && current != '!' && current != '?') {
                index++;
                continue;
            }
            int end = index + 1;
            while (end < prepared.length() && isClosing(prepared.charAt(end))) {
                end++;
            }
            int next = end;
            while (next < prepared.length() && Character.isWhitespace(prepared.charAt(next))) {
                next++;
            }
            boolean separated = end == prepared.length() || next > end;
            boolean lowerCaseContinuation = current == '.'
                    && next < prepared.length()
                    && Character.isLowerCase(prepared.charAt(next));
            if (!separated || lowerCaseContinuation) {
                index = end;
                continue;
            }
            sentences.add(prepared.substring(start, end).trim());
            start = next;
            index = next;
        }
        if (start < prepared.length()) {
            sentences.add(prepared.substring(start).trim());
        }
        return sentences;
    }

    private boolean startsNewUnit(String previous, String current) {
        if (previous.isBlank()) {
            return true;
        }
        char last = previous.charAt(previous.length() - 1);
        if (last == '.' || last == '!' || last == '?') {
            return true;
        }
        char first = current.charAt(0);
        return Character.isUpperCase(first) || Character.isDigit(first) || first == '[' || first == '"';
    }

    private String normalizeCitations(String text) {
        return TRAILING_CITATIONS.matcher(text)
                .replaceAll(match -> " " + match.group(2).trim() + match.group(1));
    }

    private String protectInlineAbbreviations(String text) {
        return INLINE_ABBREVIATION.matcher(text)
                .replaceAll(match -> match.group().replace('.', PROTECTED_DOT));
    }

    private boolean hasClaim(String sentence) {
        String withoutCitations = CITATION.matcher(sentence).replaceAll("");
        return withoutCitations.matches(".*[\\p{L}\\p{N}].*");
    }

    private boolean isCitationOnly(String text) {
        return !text.isBlank() && CITATION.matcher(text).replaceAll("").trim().isEmpty();
    }

    private boolean isClosing(char value) {
        return value == '"' || value == '\'' || value == ')' || value == ']' || value == '}'
                || value == '”' || value == '’';
    }

    private void appendToLast(List<String> units, String content) {
        if (units.isEmpty()) {
            return;
        }
        int last = units.size() - 1;
        units.set(last, units.get(last) + " " + content);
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
            return invalid(error, 0.0);
        }

        static ValidationResult invalid(String error, double coverage) {
            return new ValidationResult(false, Set.of(), coverage, error);
        }
    }
}