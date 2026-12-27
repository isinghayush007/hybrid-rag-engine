package io.github.isinghayush007.hybridrag.rerank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class CoherePropertiesTest {

    @Test
    void defaultsBlankApiKeyAndBaseUrl() {
        CohereProperties properties = new CohereProperties(null, "  ", "rerank-v3.5", 5, 4000);

        assertThat(properties.apiKey()).isEmpty();
        assertThat(properties.baseUrl()).isEqualTo("https://api.cohere.com/v2");
    }

    @Test
    void allowsBlankApiKey() {
        CohereProperties properties = new CohereProperties("  ", "http://localhost", "rerank-v3.5", 1, 1);

        assertThat(properties.apiKey()).isEqualTo("  ");
    }

    @Test
    void toStringRedactsApiKey() {
        CohereProperties properties = new CohereProperties("sk-secret", "url", "model", 5, 4000);

        assertThat(properties.toString()).doesNotContain("sk-secret").contains("REDACTED");
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CohereProperties("", "url", " ", 5, 4000))
                .withMessageContaining("model");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CohereProperties("", "url", "model", 0, 4000))
                .withMessageContaining("topN");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CohereProperties("", "url", "model", 5, 0))
                .withMessageContaining("timeoutMillis");
    }
}