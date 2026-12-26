package io.github.isinghayush007.hybridrag.document;

import java.util.List;
import java.util.Locale;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;

final class TextCollectingVisitor implements NodeVisitor {

    private final List<ParsedDocument.Section> sections;
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder headingText = new StringBuilder();
    private List<String> headingPath = List.of();
    private int headingLevel;
    private int ignoredDepth;
    private int preformattedDepth;

    TextCollectingVisitor(List<ParsedDocument.Section> sections) {
        this.sections = sections;
    }

    @Override
    public void head(Node node, int depth) {
        if (node instanceof Element element) {
            String tag = element.tagName().toLowerCase(Locale.ROOT);
            if (Constants.IGNORED_TAGS.contains(tag)) {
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
                appendLineBreak();
                return;
            }
            if (Constants.BLOCK_TAGS.contains(tag)) {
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
        if (Constants.IGNORED_TAGS.contains(tag)) {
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
        if (Constants.BLOCK_TAGS.contains(tag)) {
            flushText();
        }
        if (tag.equals("pre")) {
            preformattedDepth = Math.max(0, preformattedDepth - 1);
        }
    }

    private void appendLineBreak() {
        if (headingLevel > 0) {
            if (!headingText.isEmpty()
                    && !Character.isWhitespace(headingText.charAt(headingText.length() - 1))) {
                headingText.append(' ');
            }
        } else {
            text.append('\n');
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
