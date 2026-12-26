package io.github.isinghayush007.hybridrag.document;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

final class HeadingPaths {

    private HeadingPaths() {
    }

    static List<String> updated(List<String> current, int level, String heading) {
        String trimmed = heading.trim();
        if (trimmed.isEmpty()) {
            return current;
        }
        if (current.isEmpty()) {
            return List.of(trimmed);
        }
        ArrayList<String> updated = new ArrayList<>(current);
        IntStream.range(updated.size(), level).forEach(index -> updated.add(""));
        updated.set(level - 1, trimmed);
        IntStream.iterate(updated.size() - 1, index -> index >= level, index -> index - 1)
                .forEach(index -> updated.remove(index));
        return List.copyOf(updated);
    }

    static List<String> displayPath(List<String> path) {
        return path.stream().filter(value -> !value.isBlank()).toList();
    }
}
