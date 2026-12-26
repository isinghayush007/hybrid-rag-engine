package io.github.isinghayush007.hybridrag.document;

import java.util.Set;

final class Constants {

    static final Set<String> IGNORED_TAGS = Set.of("script", "style", "noscript", "template");
    static final Set<String> BLOCK_TAGS = Set.of(
            "address", "article", "aside", "blockquote", "body", "dd", "div", "dl", "dt",
            "fieldset", "figcaption", "figure", "footer", "form", "header", "li", "main",
            "nav", "ol", "p", "pre", "section", "table", "tbody", "td", "tfoot", "th",
            "thead", "tr", "ul");

    private Constants() {
    }
}
