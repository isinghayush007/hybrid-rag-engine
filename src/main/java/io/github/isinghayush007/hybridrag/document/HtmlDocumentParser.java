package io.github.isinghayush007.hybridrag.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

public class HtmlDocumentParser implements DocumentParser {

    private static final Set<String> IGNORED_TAGS = Set.of("script", "style", "noscript", "template");
    private static final Set<String> BLOCK_TAGS = Set.of(
            "address", "article", "aside", "blockquote", "body", "dd", "div", "dl", "dt",
            "fieldset", "figcaption", "figure", "footer", "form", "header", "li", "main",
            "nav", "ol", "p", "pre", "section", "table", "tbody", "td", "tfoot", "th",
            "thead", "tr", "ul");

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

    private static final class TextCollectingVisitor implements NodeVisitor {

        private final List<ParsedDocument.Section> sections;
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder headingText = new StringBuilder();
        private List<String> headingPath = List.of();
        private int headingLevel;
        private int ignoredDepth;
        private int preformattedDepth;

        private TextCollectingVisitor(List<ParsedDocument.Section> sections) {
            this.sections = sections;
        }

        @Override
        public void head(Node node, int depth) {
            if (node instanceof Element element) {
                String tag = element.tagName().toLowerCase(Locale.ROOT);
                if (IGNORED_TAGS.contains(tag)) {
                    ignoredDepth++;
                    return;
                }
                if (ignoredDepth > 0) {
                    return;
                }
                if (tag.matches("h[1-6]")) {
                    flushText();
                    headingLevel = Integer.parseInt(tag.substring(1));
                    headingText.setLength(0);
                    return;
                }
                if (tag.equals("br")) {
                    if (headingLevel > 0) {
                        if (!headingText.isEmpty()
                                && !Character.isWhitespace(headingText.charAt(headingText.length() - 1))) {
                            headingText.append(' ');
                        }
                    } else {
                        text.append('\n');
                    }
                    return;
                }
                if (BLOCK_TAGS.contains(tag)) {
                    flushText();
                }
                if (tag.equals("pre")) {
                    preformattedDepth++;
                }
            } else if (node instanceof TextNode textNode && ignoredDepth == 0) {
                String value = textNode.getWholeText();
                if (headingLevel > 0) {
                    headingText.append(value);
                } else {
                    appendText(value);
                }
            }
        }

        @Override
        public void tail(Node node, int depth) {
            if (!(node instanceof Element element)) {
                return;
            }
            String tag = element.tagName().toLowerCase(Locale.ROOT);
            if (IGNORED_TAGS.contains(tag)) {
                ignoredDepth = Math.max(0, ignoredDepth - 1);
                return;
            }
            if (ignoredDepth > 0) {
                return;
            }
            if (headingLevel > 0 && tag.matches("h[1-6]")) {
                headingPath = HeadingPaths.updated(headingPath, headingLevel, headingText.toString());
                headingLevel = 0;
                headingText.setLength(0);
                return;
            }
            if (BLOCK_TAGS.contains(tag)) {
                flushText();
            }
            if (tag.equals("pre")) {
                preformattedDepth = Math.max(0, preformattedDepth - 1);
            }
        }

        private void appendText(String value) {
            if (preformattedDepth > 0) {
                text.append(value);
            } else if (value.isBlank()) {
                if (!text.isEmpty() && !Character.isWhitespace(text.charAt(text.length() - 1))) {
                    text.append(' ');
                }
            } else {
                text.append(value);
            }
        }

        private void flushText() {
            if (text.isEmpty()) {
                return;
            }
            String value = preformattedDepth > 0
                    ? text.toString().strip()
                    : text.toString().replaceAll("\s+", " ").trim();
            if (!value.isBlank()) {
                sections.add(new ParsedDocument.Section(headingPath, value, null));
            }
            text.setLength(0);
        }
    }
}
