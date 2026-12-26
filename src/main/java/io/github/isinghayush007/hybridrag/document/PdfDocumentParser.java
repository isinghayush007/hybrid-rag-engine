package io.github.isinghayush007.hybridrag.document;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

public class PdfDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String fileName, String contentType) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(contentType);
    }

    @Override
    public ParsedDocument parse(byte[] content, String sourceUri) throws IOException {
        List<ParsedDocument.Section> sections = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            String title = document.getDocumentInformation().getTitle();
            List<String> headingPath = title == null || title.isBlank()
                    ? List.of() : List.of(title.trim());
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document).trim();
                if (pageText.isBlank()) {
                    continue;
                }
                for (String block : pageText.split("\\R\\s*\\R")) {
                    if (!block.isBlank()) {
                        sections.add(new ParsedDocument.Section(headingPath, block.trim(), page));
                    }
                }
            }

            if (sections.isEmpty()) {
                throw new UnsupportedDocumentException(
                        "UNSUPPORTED_OCR_REQUIRED",
                        "The PDF contains no extractable text; OCR is not supported");
            }
            return new ParsedDocument(title, sections);
        }
    }
}
