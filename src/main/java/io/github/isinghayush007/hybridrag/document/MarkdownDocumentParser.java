package io.github.isinghayush007.hybridrag.document;

import com.vladsch.flexmark.ast.Heading;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.ast.TextCollectingVisitor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MarkdownDocumentParser implements DocumentParser {

    private final Parser parser = Parser.builder().build();

    @Override
    public boolean supports(String fileName, String contentType) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown")
                || MediaTypes.matches(contentType, "text/markdown");
    }

    @Override
    public ParsedDocument parse(byte[] content, String sourceUri) {
        Node document = parser.parse(new String(content, StandardCharsets.UTF_8));
        TextCollectingVisitor textCollector = new TextCollectingVisitor();
        List<ParsedDocument.Section> sections = new ArrayList<>();
        List<String> headingPath = List.of();
        String title = null;

        for (Node node : document.getChildren()) {
            if (node instanceof Heading heading) {
                String headingText = textCollector.collectAndGetText(heading).trim();
                if (!headingText.isBlank()) {
                    if (title == null && heading.getLevel() == 1) {
                        title = headingText;
                    }
                    headingPath = HeadingPaths.updated(headingPath, heading.getLevel(), headingText);
                }
                continue;
            }

            String text = textCollector.collectAndGetText(node).trim();
            if (!text.isBlank()) {
                sections.add(new ParsedDocument.Section(headingPath, text, null));
            }
        }

        return new ParsedDocument(title, sections);
    }
}
