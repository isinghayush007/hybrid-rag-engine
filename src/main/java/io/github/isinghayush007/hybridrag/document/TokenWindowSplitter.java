package io.github.isinghayush007.hybridrag.document;

import com.knuddels.jtokkit.api.Encoding;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

public final class TokenWindowSplitter {

    private final Encoding encoding;
    private final int maxTokens;
    private final int overlapTokens;

    public TokenWindowSplitter(Encoding encoding, int maxTokens, int overlapTokens) {
        this.encoding = encoding;
        this.maxTokens = maxTokens;
        this.overlapTokens = overlapTokens;
    }

    public List<String> split(String text) {
        String normalized = text.strip();
        if (normalized.isEmpty()) {
            return List.of();
        }
        if (tokenCount(normalized) <= maxTokens) {
            return List.of(normalized);
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < normalized.length()) {
            int hardEnd = largestFittingEnd(normalized, start);
            int end = naturalEnd(normalized, start, hardEnd);
            String chunk = normalized.substring(start, end).strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end >= normalized.length()) {
                break;
            }

            int nextStart = overlapStart(normalized, start, end);
            start = nextStart > start ? nextStart : end;
        }
        return chunks;
    }

    private int largestFittingEnd(String text, int start) {
        int remainingChars = text.length() - start;
        int high = initialWindow(remainingChars);
        while (high < remainingChars) {
            int candidateEnd = codePointSafeEnd(text, start, high);
            if (tokenCount(text.substring(start, candidateEnd)) > maxTokens) {
                break;
            }
            int doubled = high > remainingChars / 2 ? remainingChars : high * 2;
            if (doubled == high) {
                break;
            }
            high = doubled;
        }

        int low = 1;
        int bestEnd = start;
        while (low <= high) {
            int candidateChars = (low + high) >>> 1;
            int candidateEnd = codePointSafeEnd(text, start, candidateChars);
            if (candidateEnd <= start) {
                low = candidateChars + 1;
                continue;
            }
            if (tokenCount(text.substring(start, candidateEnd)) <= maxTokens) {
                bestEnd = candidateEnd;
                low = candidateChars + 1;
            } else {
                high = candidateChars - 1;
            }
        }
        if (bestEnd == start) {
            return text.offsetByCodePoints(start, 1);
        }
        return bestEnd;
    }

    private int initialWindow(int remainingChars) {
        long estimate = Math.max(1L, (long) maxTokens * 8);
        return (int) Math.min(remainingChars, estimate);
    }

    private int codePointSafeEnd(String text, int start, int charCount) {
        int end = start + charCount;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
            return end - 1;
        }
        return end;
    }

    private int naturalEnd(String text, int start, int hardEnd) {
        if (hardEnd >= text.length()) {
            return hardEnd;
        }
        String window = text.substring(start, hardEnd);
        int boundary = lastWhitespace(window);
        if (boundary < window.length() / 2) {
            return hardEnd;
        }
        int candidate = start + boundary;
        return candidate > start ? candidate : hardEnd;
    }

    private int overlapStart(String text, int start, int end) {
        if (overlapTokens == 0) {
            return end;
        }
        int codePoints = text.codePointCount(start, end);
        int low = 0;
        int high = codePoints;
        int bestStart = end;
        while (low <= high) {
            int candidateCount = (low + high) >>> 1;
            int candidateStart = text.offsetByCodePoints(end, -candidateCount);
            if (tokenCount(text.substring(candidateStart, end)) <= overlapTokens) {
                bestStart = candidateStart;
                low = candidateCount + 1;
            } else {
                high = candidateCount - 1;
            }
        }

        if (bestStart > start && bestStart < end) {
            int firstWhitespace = firstWhitespace(text, bestStart, end);
            if (firstWhitespace >= 0 && firstWhitespace + 1 < end) {
                return firstWhitespace + 1;
            }
        }
        return bestStart;
    }

    private int lastWhitespace(String value) {
        return IntStream.iterate(value.length() - 1, index -> index >= 0, index -> index - 1)
                .filter(index -> Character.isWhitespace(value.charAt(index)))
                .findFirst()
                .orElse(-1);
    }

    private int firstWhitespace(String text, int start, int end) {
        return IntStream.range(start, end)
                .filter(index -> Character.isWhitespace(text.charAt(index)))
                .findFirst()
                .orElse(-1);
    }

    private int tokenCount(String text) {
        return encoding.countTokensOrdinary(text);
    }
}
