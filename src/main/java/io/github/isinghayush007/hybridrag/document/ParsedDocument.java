package io.github.isinghayush007.hybridrag.document;

import java.util.List;

public record ParsedDocument(String title, List<Section> sections) {

    public ParsedDocument {
        sections = sections == null ? List.of() : List.copyOf(sections);
    }

    public record Section(List<String> headingPath, String text, Integer pageNumber) {

        public Section {
            headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
        }
    }
}
