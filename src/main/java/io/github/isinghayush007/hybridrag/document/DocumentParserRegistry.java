package io.github.isinghayush007.hybridrag.document;

import java.io.IOException;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class DocumentParserRegistry {

    /** Bump when parser output changes; dependency versions are tracked in pom.xml. */
    public static final String PARSER_VERSION = "1";

    private final List<DocumentParser> parsers;

    public DocumentParserRegistry() {
        this(List.of(new MarkdownDocumentParser(), new HtmlDocumentParser(), new PdfDocumentParser()));
    }

    DocumentParserRegistry(List<DocumentParser> parsers) {
        this.parsers = List.copyOf(parsers);
    }

    public boolean supports(String fileName, String contentType) {
        return parsers.stream().anyMatch(parser -> parser.supports(fileName, contentType));
    }

    public ParsedDocument parse(String fileName, String contentType, byte[] content, String sourceUri)
            throws IOException {
        return parsers.stream()
                .filter(parser -> parser.supports(fileName, contentType))
                .findFirst()
                .orElseThrow(() -> new UnsupportedDocumentException(
                        "UNSUPPORTED_DOCUMENT_TYPE", "No parser supports the supplied document"))
                .parse(content, sourceUri);
    }
}
