package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class CorpusManifestLoaderTest {

    private final CorpusManifestLoader loader = new CorpusManifestLoader();

    @Test
    void parsesSmallManifestWithSourceAndPageMetadata() {
        CorpusManifest manifest = loader.parse(manifest(2), ValidationMode.SMALL);

        assertThat(manifest.datasetVersion()).isEqualTo("test-dataset-v1");
        assertThat(manifest.pageCount()).isEqualTo(2);
        CorpusManifest.Source source = manifest.sources().getFirst();
        assertThat(source.sourceKey()).isEqualTo("Example Docs@1.2");
        assertThat(source.sourceUrls()).containsExactly("https://docs.example.test/");
        assertThat(source.retrievalDate()).isEqualTo(LocalDate.parse("2026-12-27"));
        assertThat(source.license()).isEqualTo("Apache-2.0");
        assertThat(source.reuseTerms()).isEqualTo("https://example.test/terms");
        assertThat(source.pages().getFirst().file()).isEqualTo("pages/page-0.html");
        assertThat(source.pages().getFirst().sha256()).hasSize(64);
    }

    @Test
    void fullModeRequiresTheDesignPageRange() {
        assertThat(loader.parse(manifest(200), ValidationMode.FULL).pageCount()).isEqualTo(200);
        assertThat(loader.parse(manifest(500), ValidationMode.FULL).pageCount()).isEqualTo(500);

        assertThatThrownBy(() -> loader.parse(manifest(199), ValidationMode.FULL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("200-500")
                .hasMessageContaining("199");
        assertThatThrownBy(() -> loader.parse(manifest(501), ValidationMode.FULL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("501");
        assertThat(loader.parse(manifest(1), ValidationMode.SMALL).pageCount()).isEqualTo(1);
    }

    @Test
    void rejectsMissingRequiredFields() {
        String json = """
                {"datasetVersion":"v1","sources":[{
                  "product":"Example","productVersion":"1","sourceUrls":["https://example.test/"],
                  "retrievalDate":"2026-12-27","license":"Apache-2.0","reuseTerms":"terms",
                  "pages":[{"url":"https://example.test/p","file":"p.html"}]
                }]}
                """;
        assertThatThrownBy(() -> loader.parse(json, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("missing required field 'sha256'");
    }

    @Test
    void rejectsUnknownFieldsAndDuplicateKeys() {
        String unknown = """
                {"datasetVersion":"v1","surprise":1,"sources":[]}
                """;
        assertThatThrownBy(() -> loader.parse(unknown, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("unknown field 'surprise'");

        String duplicate = """
                {"datasetVersion":"v1","datasetVersion":"v2","sources":[]}
                """;
        assertThatThrownBy(() -> loader.parse(duplicate, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("invalid JSON");
    }

    @Test
    void rejectsDuplicateSourcesAndPages() {
        String duplicateSource = """
                {"datasetVersion":"v1","sources":[
                  %s,
                  %s
                ]}
                """.formatted(source("Example", "1", "https://example.test/a", "a.html"),
                        source("Example", "1", "https://example.test/b", "b.html"));
        assertThatThrownBy(() -> loader.parse(duplicateSource, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("duplicate source 'Example@1'");

        String duplicateUrl = """
                {"datasetVersion":"v1","sources":[
                  %s,
                  %s
                ]}
                """.formatted(source("One", "1", "https://example.test/a", "a.html"),
                        source("Two", "1", "https://example.test/a", "b.html"));
        assertThatThrownBy(() -> loader.parse(duplicateUrl, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("duplicate page URL");

        String duplicateFile = """
                {"datasetVersion":"v1","sources":[
                  %s,
                  %s
                ]}
                """.formatted(source("One", "1", "https://example.test/a", "same.html"),
                        source("Two", "1", "https://example.test/b", "same.html"));
        assertThatThrownBy(() -> loader.parse(duplicateFile, ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("duplicate local filename");
    }

    @Test
    void rejectsBadDatesUrlsAndChecksums() {
        assertThatThrownBy(() -> loader.parse(
                manifest(1).replace("2026-12-27", "12/27/2026"), ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("retrievalDate");
        assertThatThrownBy(() -> loader.parse(
                manifest(1).replace("https://docs.example.test/page-0", "file:///tmp/page"),
                ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("HTTP(S)");
        assertThatThrownBy(() -> loader.parse(
                manifest(1).replace("a".repeat(64), "xyz"), ValidationMode.SMALL))
                .isInstanceOf(CorpusManifestException.class)
                .hasMessageContaining("sha256");
    }

    @Test
    void rejectsUnsafeLocalFilenames() {
        for (String file : new String[] {"/tmp/a.html", "../a.html", "a/../../b.html", "a\\\\b.html"}) {
            String json = """
                    {"datasetVersion":"v1","sources":[
                      %s
                    ]}
                    """.formatted(source("Example", "1", "https://example.test/a", file));
            assertThatThrownBy(() -> loader.parse(json, ValidationMode.SMALL))
                    .as(file)
                    .isInstanceOf(CorpusManifestException.class)
                    .hasMessageContaining("local filename");
        }
    }

    private static String manifest(int pages) {
        StringBuilder json = new StringBuilder("""
                {"datasetVersion":"test-dataset-v1","sources":[{
                  "product":"Example Docs","productVersion":"1.2",
                  "sourceUrls":["https://docs.example.test/"],
                  "retrievalDate":"2026-12-27","license":"Apache-2.0",
                  "reuseTerms":"https://example.test/terms","pages":[""");
        for (int index = 0; index < pages; index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append("""
                    {"url":"https://docs.example.test/page-%d","file":"pages/page-%d.html","sha256":"%s"}
                    """.formatted(index, index, "a".repeat(64)));
        }
        json.append("]}]}");
        return json.toString();
    }

    private static String source(String product, String version, String url, String file) {
        return """
                {"product":"%s","productVersion":"%s","sourceUrls":["https://example.test/"],
                  "retrievalDate":"2026-12-27","license":"Apache-2.0","reuseTerms":"terms",
                  "pages":[{"url":"%s","file":"%s","sha256":"%s"}]}
                """.formatted(product, version, url, file, "a".repeat(64));
    }
}