package io.github.isinghayush007.hybridrag.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.select.NodeTraversor;

public class HtmlDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String fileName, String contentType) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".html") || name.endsWith(".htm")
                || MediaTypes.matches(contentType, "text/html");
    }

    @Override
    public ParsedDocument parse(byte[] content, String sourceUri) throws IOException {
        org.jsoup.nodes.Document document =
                Jsoup.parse(new ByteArrayInputStream(content), null, sourceUri);
        List<ParsedDocument.Section> sections = new ArrayList<>();
        NodeTraversor.traverse(new TextCollectingVisitor(sections), document.body());

        String title = document.title().isBlank() ? null : document.title().trim();
        return new ParsedDocument(title, sections);
    }
}
