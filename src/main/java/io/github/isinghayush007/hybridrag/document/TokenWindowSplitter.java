package io.github.isinghayush007.hybridrag.document;

import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.IntArrayList;
import java.util.ArrayList;
import java.util.List;

final class TokenWindowSplitter {

    private final Encoding encoding;
    private final int maxTokens;
    private final int overlapTokens;

    TokenWindowSplitter(Encoding encoding, int maxTokens, int overlapTokens) {
        this.encoding = encoding;
        this.maxTokens = maxTokens;
        this.overlapTokens = overlapTokens;
    }

    List<String> split(String text) {
        String normalized = text.strip();
        if (normalized.isEmpty()) {
            return List.of();
        }

        int[] tokens = encoding.encodeOrdinary(normalized).toArray();
        if (tokens.length <= maxTokens) {
            return List.of(normalized);
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < tokens.length) {
            int end = Math.min(start + maxTokens, tokens.length);
            if (end < tokens.length) {
                end = naturalEnd(tokens, start, end);
            }

            String chunk = decode(tokens, start, end).strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end >= tokens.length) {
                break;
            }

            int nextStart = Math.max(start + 1, end - overlapTokens);
            nextStart = skipPartialLeadingWord(tokens, nextStart, end);
            start = nextStart;
        }
        return chunks;
    }

    private int naturalEnd(int[] tokens, int start, int end) {
        String candidate = decode(tokens, start, end);
        int boundary = Math.max(candidate.lastIndexOf('\n'), candidate.lastIndexOf(' '));
        if (boundary < candidate.length() / 2) {
            return end;
        }

        int prefixTokens = encoding.countTokensOrdinary(candidate.substring(0, boundary));
        int adjusted = start + prefixTokens;
        return adjusted > start && adjusted < end ? adjusted : end;
    }

    private int skipPartialLeadingWord(int[] tokens, int start, int end) {
        String overlap = decode(tokens, start, end);
        if (overlap.isEmpty() || Character.isWhitespace(overlap.charAt(0))) {
            return start;
        }

        int firstWhitespace = firstWhitespace(overlap);
        if (firstWhitespace < 0) {
            return end;
        }
        int skippedTokens = encoding.countTokensOrdinary(overlap.substring(0, firstWhitespace + 1));
        int adjusted = start + skippedTokens;
        return adjusted > start && adjusted < end ? adjusted : end;
    }

    private int firstWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private String decode(int[] tokens, int start, int end) {
        IntArrayList slice = new IntArrayList(end - start);
        for (int i = start; i < end; i++) {
            slice.add(tokens[i]);
        }
        return encoding.decode(slice);
    }
}
