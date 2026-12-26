package io.github.isinghayush007.hybridrag.document;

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
                        org.assertj.core.api.Assertions.assertThat(exception.getCode())
                                .isEqualTo("UNSUPPORTED_DOCUMENT_TYPE"));
    }
}
