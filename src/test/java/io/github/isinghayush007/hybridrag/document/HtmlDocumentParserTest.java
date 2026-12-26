package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class HtmlDocumentParserTest {

    private final HtmlDocumentParser parser = new HtmlDocumentParser();

    @Test
    void extractsTitleHeadingsAndBlocks() throws Exception {
        String html = """
                <html>
                <head><title>PostgreSQL Guide</title></head>
                <body>
                  <h1>Connections</h1>
                  <p>Use a bounded pool.</p>
                  <h2>Timeouts</h2>
                  <pre>connect_timeout=10</pre>
                </body>
                </html>
                """;

        ParsedDocument document = parser.parse(
                html.getBytes(StandardCharsets.UTF_8), "https://example.test/postgres");

        assertThat(document.title()).isEqualTo("PostgreSQL Guide");
        assertThat(document.sections())
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("Connections");
                    assertThat(section.text()).isEqualTo("Use a bounded pool.");
                })
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("Connections", "Timeouts");
                    assertThat(section.text()).contains("connect_timeout=10");
                });
    }

    @Test
    void preservesTextInGenericContainers() throws Exception {
        String html = """
                <html>
                <body>
                  <div>Hello <span>world</span></div>
                  <section>Section text</section>
                  <div><span>Nested</span></div>
                </body>
                </html>
                """;

        ParsedDocument document = parser.parse(
                html.getBytes(StandardCharsets.UTF_8), "https://example.test/generic");

        assertThat(document.sections())
                .extracting(ParsedDocument.Section::text)
                .containsExactly("Hello world", "Section text", "Nested");
    }

    @Test
    void separatesHeadingLinesAndFlushesBeforePreformattedBlocks() throws Exception {
        String html = """
                <html>
                <body>
                  <h2>Hello<br>World</h2>
                  <div>Before <pre>line1
                line2</pre></div>
                </body>
                </html>
                """;

        ParsedDocument document = parser.parse(
                html.getBytes(StandardCharsets.UTF_8), "https://example.test/edge-cases");

        assertThat(document.sections())
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("", "Hello World");
                    assertThat(HeadingPaths.displayPath(section.headingPath()))
                            .containsExactly("Hello World");
                })
                .anySatisfy(section -> assertThat(section.text()).isEqualTo("Before"))
                .anySatisfy(section -> assertThat(section.text()).contains("line1").contains("line2"));
    }

    @Test
    void keepsSameLevelHeadingsAsSiblingsWhenDocumentStartsAtH2() throws Exception {
        String html = """
                <html>
                <body>
                  <h2>First</h2>
                  <p>alpha</p>
                  <h2>Second</h2>
                  <p>beta</p>
                </body>
                </html>
                """;

        ParsedDocument document = parser.parse(
                html.getBytes(StandardCharsets.UTF_8), "https://example.test/siblings");

        assertThat(document.sections())
                .extracting(ParsedDocument.Section::headingPath)
                .containsExactly(
                        java.util.List.of("", "First"),
                        java.util.List.of("", "Second"));
        assertThat(document.sections())
                .extracting(section -> HeadingPaths.displayPath(section.headingPath()))
                .containsExactly(
                        java.util.List.of("First"),
                        java.util.List.of("Second"));
    }

    @Test
    void acceptsMediaTypeParameters() {
        assertThat(parser.supports("README", "text/html; charset=UTF-8")).isTrue();
    }
}
