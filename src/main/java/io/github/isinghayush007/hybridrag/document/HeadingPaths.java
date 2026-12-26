package io.github.isinghayush007.hybridrag.document;

import java.util.ArrayList;
import java.util.List;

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
        while (updated.size() < level) {
            updated.add("");
        }
        updated.set(level - 1, trimmed);
        for (int i = updated.size() - 1; i >= level; i--) {
            updated.remove(i);
        }
        return List.copyOf(updated);
    }

    static List<String> displayPath(List<String> path) {
        return path.stream().filter(value -> !value.isBlank()).toList();
    }
}
