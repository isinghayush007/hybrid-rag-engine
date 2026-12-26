package io.github.isinghayush007.hybridrag.document;

import java.io.IOException;

public interface DocumentParser {

    boolean supports(String fileName, String contentType);

    ParsedDocument parse(byte[] content, String sourceUri) throws IOException;
}
