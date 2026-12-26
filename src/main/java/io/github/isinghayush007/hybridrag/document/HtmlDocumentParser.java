package io.github.isinghayush007.hybridrag.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

public class HtmlDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String fileName, String contentType) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".html") || name.endsWith(".htm")
                || "text/html".equalsIgnoreCase(contentType);
    }

    @Override
    public ParsedDocument parse(byte[] content, String sourceUri) throws IOException {
        org.jsoup.nodes.Document document =
                Jsoup.parse(new ByteArrayInputStream(content), null, sourceUri);
        List<ParsedDocument.Section> sections = new ArrayList<>();
        List<String> headingPath = List.of();

        for (Element element : document.body().children()) {
            headingPath = collect(element, headingPath, sections);
        }

        String title = document.title().isBlank() ? null : document.title().trim();
        return new ParsedDocument(title, sections);
    }

    private List<String> collect(Element element, List<String> headingPath,
                                 List<ParsedDocument.Section> sections) {
        String tag = element.tagName().toLowerCase(Locale.ROOT);
        if (tag.matches("h[1-6]")) {
            String heading = element.text().trim();
            return heading.isBlank() ? headingPath
                    : HeadingPaths.updated(headingPath, Integer.parseInt(tag.substring(1)), heading);
        }

        if (isTextBlock(tag)) {
            String text = tag.equals("pre") ? element.wholeText().trim() : element.text().trim();
            if (!text.isBlank()) {
                sections.add(new ParsedDocument.Section(headingPath, text, null));
            }
            return headingPath;
        }

        List<String> current = headingPath;
        for (Element child : element.children()) {
            current = collect(child, current, sections);
        }
        return current;
    }

    private boolean isTextBlock(String tag) {
        return switch (tag) {
            case "p", "pre", "li", "blockquote", "tr" -> true;
            default -> false;
        };
    }
}
