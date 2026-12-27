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
    private static final Pattern HEADING_LINE = Pattern.compile(
            "^\\s*(?:#{1,6}\\s+.*|\\*\\*[^*]+\\*\\*:?|__[^_]+__):?\\s*$");
    private static final Pattern INLINE_ONLY_ABBREVIATION = Pattern.compile(
            "\\b(?:e\\.g|i\\.e|cf|vs|dr|mr|mrs|ms|prof|fig|st|jr)\\.",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_CITATIONS =
            Pattern.compile("([.!?])\\s*((?:" + CITATION_PATTERN + "\\s*)+)");
    private static final Set<String> SMALL_HEADING_WORDS =
            Set.of("a", "an", "and", "as", "at", "by", "for", "in", "it", "of", "on", "or", "the", "to",
                    "with");
    private static final Set<String> HEADING_WORDS = Set.of(
            "answer", "answers", "background", "best", "case", "cases", "conclusion", "context",
            "detail", "details", "example", "examples", "finding", "findings", "getting", "guide", "how",
            "implementation", "introduction", "key", "need", "next", "note", "notes", "overview",
            "practices", "problem", "question", "recommendation", "recommendations", "reference",
            "references", "response", "result", "results", "solution", "sources", "started", "step",
            "steps", "studies", "summary", "takeaways", "technical", "use", "usage", "what", "works",
            "you");
    private static final Set<String> COMMON_LEADING_VERBS = Set.of(
            "add", "answer", "call", "check", "cite", "configure", "create", "delete", "disable",
            "enable", "ensure", "follow", "install", "note", "provide", "read", "retrieve", "return",
            "run", "send", "set", "store", "support", "update", "use", "write");
    private static final Set<String> SENTENCE_CAPABLE_ABBREVIATIONS =
            Set.of("a.m.", "etc.", "no.", "p.m.", "u.k.", "u.s.");
    private static final Set<String> ALL_CAPS_CONTINUATION_ABBREVIATIONS = Set.of("u.k.", "u.s.");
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
            if (line.isEmpty()) {
                continue;
            }
            boolean listItem = LIST_ITEM.matcher(line).matches();
            if (HEADING_LINE.matcher(line).matches() || (!listItem && isLikelyPlainHeading(line))) {
                continue;
            }
            String content = LIST_MARKER.matcher(line).replaceFirst("").trim();
            if (content.isEmpty()) {
                continue;
            }
            if (isCitationOnly(content)) {
                appendToLast(units, content);
                continue;
            }
            boolean indented = rawLine.length() > rawLine.stripLeading().length();
            if (previousWasListItem && indented && !listItem) {
                appendToLast(units, content);
            } else if (units.isEmpty() || listItem || startsNewUnit(units.getLast(), content)) {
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
            boolean continuation = false;
            if (current == '.' && next < prepared.length()) {
                String abbreviation = abbreviationToken(prepared, index);
                continuation = abbreviation != null
                        ? isAbbreviationContinuation(prepared, next)
                                || (ALL_CAPS_CONTINUATION_ABBREVIATIONS.contains(abbreviation)
                                        && isAllCapsWord(prepared, next))
                        : Character.isLowerCase(prepared.charAt(next));
            }
            if (!separated || continuation) {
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

    private String abbreviationToken(String text, int periodIndex) {
        int start = periodIndex - 1;
        while (start >= 0) {
            char current = text.charAt(start);
            if (!Character.isLetterOrDigit(current) && current != '.') {
                break;
            }
            start--;
        }
        String token = text.substring(start + 1, periodIndex + 1).toLowerCase(Locale.ROOT);
        return SENTENCE_CAPABLE_ABBREVIATIONS.contains(token) ? token : null;
    }

    private boolean isAbbreviationContinuation(String text, int start) {
        char first = text.charAt(start);
        return Character.isLowerCase(first) || Character.isDigit(first);
    }

    private boolean isAllCapsWord(String text, int start) {
        if (!Character.isUpperCase(text.charAt(start))) {
            return false;
        }
        int end = start;
        while (end < text.length() && Character.isLetter(text.charAt(end))) {
            end++;
        }
        String word = text.substring(start, end);
        return word.length() > 1 && word.equals(word.toUpperCase(Locale.ROOT));
    }

    private boolean isLikelyPlainHeading(String line) {
        if (CITATION.matcher(line).find()) {
            return false;
        }
        String trimmed = line.trim();
        if (trimmed.endsWith(".") || trimmed.indexOf('!') >= 0 || trimmed.indexOf('?') >= 0
                || trimmed.indexOf(',') >= 0) {
            return false;
        }
        if (trimmed.endsWith(":")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        String[] words = trimmed.split("\\s+");
        if (words.length == 0 || words.length > 6) {
            return false;
        }
        if (words.length == 1) {
            return true;
        }
        if (isTitleCaseHeading(words)) {
            return true;
        }
        return List.of(words).stream().allMatch(this::isHeadingWord);
    }

    private boolean isTitleCaseHeading(String[] words) {
        if (words.length > 3) {
            return false;
        }
        String firstWord = cleanWord(words[0]).toLowerCase(Locale.ROOT);
        if (COMMON_LEADING_VERBS.contains(firstWord)) {
            String secondWord = cleanWord(words[1]).toLowerCase(Locale.ROOT);
            if (!HEADING_WORDS.contains(secondWord) && !SMALL_HEADING_WORDS.contains(secondWord)) {
                return false;
            }
        }
        return List.of(words).stream().allMatch(word -> {
            String cleaned = cleanWord(word);
            return cleaned.isEmpty()
                    || SMALL_HEADING_WORDS.contains(cleaned.toLowerCase(Locale.ROOT))
                    || Character.isUpperCase(cleaned.charAt(0));
        });
    }

    private boolean isHeadingWord(String word) {
        String cleaned = cleanWord(word);
        if (cleaned.isEmpty()) {
            return true;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        return SMALL_HEADING_WORDS.contains(lower)
                || HEADING_WORDS.contains(lower)
                || cleaned.chars().allMatch(Character::isDigit);
    }

    private String cleanWord(String word) {
        return word.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
    }

    private String normalizeCitations(String text) {
        return TRAILING_CITATIONS.matcher(text)
                .replaceAll(match -> " " + match.group(2).trim() + match.group(1) + " ");
    }

    private String protectInlineAbbreviations(String text) {
        return INLINE_ONLY_ABBREVIATION.matcher(text)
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