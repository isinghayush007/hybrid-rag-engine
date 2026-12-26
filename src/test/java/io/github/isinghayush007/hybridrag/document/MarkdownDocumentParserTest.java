package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MarkdownDocumentParserTest {

    private final MarkdownDocumentParser parser = new MarkdownDocumentParser();

    @Test
    void preservesHeadingPathsAndCodeBlocks() {
        String markdown = """
                # Spring Boot
                Intro paragraph.

                ## Data Access
                Use `JdbcClient` for queries.

                ```java
                JdbcClient client = jdbcClient.sql("select 1");
                ```

                ## Web
                MVC uses virtual threads.
                """;

        ParsedDocument document = parser.parse(markdown.getBytes(StandardCharsets.UTF_8), "guide.md");

        assertThat(document.title()).isEqualTo("Spring Boot");
        assertThat(document.sections())
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("Spring Boot", "Data Access");
                    assertThat(section.text()).contains("JdbcClient");
                })
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("Spring Boot", "Data Access");
                    assertThat(section.text()).contains("jdbcClient.sql");
                })
                .anySatisfy(section -> {
                    assertThat(section.headingPath()).containsExactly("Spring Boot", "Web");
                    assertThat(section.text()).contains("virtual threads");
                });
    }

    @Test
    void stripsInlineMarkupFromHeadingsAndPreservesHeadingLevels() {
        String markdown = """
                # Guide
                ### Use `JdbcClient` with **bold** and [links](https://example.test)
                Body text.
                """;

        ParsedDocument document = parser.parse(markdown.getBytes(StandardCharsets.UTF_8), "guide.md");

        assertThat(document.sections()).singleElement().satisfies(section ->
                assertThat(section.headingPath())
                        .containsExactly("Guide", "", "Use JdbcClient with bold and links"));
    }

    @Test
    void keepsSameLevelHeadingsAsSiblingsWhenDocumentStartsAtH2() {
        String markdown = """
                ## First
                alpha

                ## Second
                beta
                """;

        ParsedDocument document = parser.parse(markdown.getBytes(StandardCharsets.UTF_8), "guide.md");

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
        assertThat(parser.supports("README", "text/markdown; charset=UTF-8")).isTrue();
    }
}
