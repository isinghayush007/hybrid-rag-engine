package io.github.isinghayush007.hybridrag.document;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.StreamSupport;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.text.PDFTextStripper;

public class PdfDocumentParser implements DocumentParser {

    @Override
    public boolean supports(String fileName, String contentType) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".pdf") || MediaTypes.matches(contentType, "application/pdf");
    }

    @Override
    public ParsedDocument parse(byte[] content, String sourceUri) throws IOException {
        List<ParsedDocument.Section> sections = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            String title = document.getDocumentInformation().getTitle();
            if (title != null && title.isBlank()) {
                title = null;
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document).trim();
                if (pageText.isBlank()) {
                    if (hasImageXObject(document.getPage(page - 1))) {
                        throw new UnsupportedDocumentException(
                                "UNSUPPORTED_OCR_REQUIRED",
                                "Page " + page + " contains images but no extractable text; "
                                        + "OCR is not supported");
                    }
                    continue;
                }
                int currentPage = page;
                Arrays.stream(pageText.split("\\R\\s*\\R"))
                        .filter(block -> !block.isBlank())
                        .forEach(block -> sections.add(
                                new ParsedDocument.Section(List.of(), block.trim(), currentPage)));
            }

            if (sections.isEmpty()) {
                throw new UnsupportedDocumentException(
                        "EMPTY_DOCUMENT", "The PDF contains no extractable text");
            }
            return new ParsedDocument(title, sections);
        }
    }

    private boolean hasImageXObject(PDPage page) {
        PDResources resources = page.getResources();
        if (resources == null) {
            return false;
        }
        return StreamSupport.stream(resources.getXObjectNames().spliterator(), false)
                .anyMatch(resources::isImageXObject);
    }
}
