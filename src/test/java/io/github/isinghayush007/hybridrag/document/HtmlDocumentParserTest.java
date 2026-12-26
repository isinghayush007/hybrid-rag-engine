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
}
