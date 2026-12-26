package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

class PdfDocumentParserTest {

    private final PdfDocumentParser parser = new PdfDocumentParser();

    @Test
    void extractsTextWithPageNumbers() throws Exception {
        byte[] pdf = pdfWithText("PostgreSQL connection timeout");

        ParsedDocument document = parser.parse(pdf, "guide.pdf");

        assertThat(document.sections()).hasSize(1);
        assertThat(document.sections().getFirst().pageNumber()).isEqualTo(1);
        assertThat(document.sections().getFirst().headingPath()).isEmpty();
        assertThat(document.sections().getFirst().text()).contains("connection timeout");
    }

    @Test
    void extractsEveryPageOfMultiPagePdfs() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            addTextPage(document, "First page");
            addTextPage(document, "Second page");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        ParsedDocument document = parser.parse(pdf, "guide.pdf");

        assertThat(document.sections())
                .extracting(ParsedDocument.Section::pageNumber)
                .containsExactly(1, 2);
        assertThat(document.sections())
                .extracting(ParsedDocument.Section::text)
                .anySatisfy(text -> assertThat(text).contains("First page"))
                .anySatisfy(text -> assertThat(text).contains("Second page"));
    }

    @Test
    void skipsBlankPages() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            addTextPage(document, "First page");
            document.addPage(new PDPage());
            addTextPage(document, "Third page");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        ParsedDocument document = parser.parse(pdf, "blank-page.pdf");

        assertThat(document.sections())
                .extracting(ParsedDocument.Section::pageNumber)
                .containsExactly(1, 3);
    }

    @Test
    void rejectsBlankPdfsAsEmptyDocuments() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(pdf, "blank.pdf"))
                .isInstanceOfSatisfying(UnsupportedDocumentException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo("EMPTY_DOCUMENT"));
    }

    @Test
    void rejectsImageOnlyPdfs() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            addImagePage(document);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(pdf, "scan.pdf"))
                .isInstanceOfSatisfying(UnsupportedDocumentException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo("UNSUPPORTED_OCR_REQUIRED"));
    }

    @Test
    void rejectsPartiallyScannedPdfs() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            addTextPage(document, "Native text page");
            addImagePage(document);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(pdf, "partial-scan.pdf"))
                .isInstanceOfSatisfying(UnsupportedDocumentException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo("UNSUPPORTED_OCR_REQUIRED");
                    assertThat(exception.getMessage()).contains("Page 2");
                });
    }

    @Test
    void acceptsMediaTypeParameters() {
        assertThat(parser.supports("document", "application/pdf; charset=binary")).isTrue();
    }

    private byte[] pdfWithText(String text) throws Exception {
        try (PDDocument document = new PDDocument()) {
            addTextPage(document, text);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private void addTextPage(PDDocument document, String text) throws Exception {
        PDPage page = new PDPage();
        document.addPage(page);
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
            stream.newLineAtOffset(50, 700);
            stream.showText(text);
            stream.endText();
        }
    }

    private void addImagePage(PDDocument document) throws Exception {
        PDPage page = new PDPage();
        document.addPage(page);
        PDImageXObject image = LosslessFactory.createFromImage(
                document, new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB));
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            stream.drawImage(image, 50, 650, 100, 100);
        }
    }
}
