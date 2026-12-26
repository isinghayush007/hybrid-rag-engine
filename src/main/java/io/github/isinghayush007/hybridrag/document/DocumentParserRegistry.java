package io.github.isinghayush007.hybridrag.document;

import java.io.IOException;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class DocumentParserRegistry {

    private final List<DocumentParser> parsers;

    public DocumentParserRegistry() {
        this(List.of(new MarkdownDocumentParser(), new HtmlDocumentParser(), new PdfDocumentParser()));
    }

    DocumentParserRegistry(List<DocumentParser> parsers) {
        this.parsers = List.copyOf(parsers);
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
