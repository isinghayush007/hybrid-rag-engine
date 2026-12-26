package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DocumentParserRegistryTest {

    private final DocumentParserRegistry registry = new DocumentParserRegistry();

    @Test
    void rejectsUnsupportedDocumentTypes() {
        assertThatThrownBy(() -> registry.parse(
                "data.csv", "text/csv", "a,b".getBytes(StandardCharsets.UTF_8), "data.csv"))
                .isInstanceOfSatisfying(UnsupportedDocumentException.class, exception ->
                        assertThat(exception.getCode()).isEqualTo("UNSUPPORTED_DOCUMENT_TYPE"));
    }

    @Test
    void acceptsMediaTypesWithParameters() {
        assertThat(registry.supports("README", "text/markdown; charset=UTF-8")).isTrue();
        assertThat(registry.supports("page", "text/html; charset=UTF-8")).isTrue();
        assertThat(registry.supports("document", "application/pdf; charset=binary")).isTrue();
    }
}
