package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ErrorSanitizerTest {

    @Test
    void removesControlCharactersAndRedactsCredentials() {
        String sanitized = ErrorSanitizer.sanitize("Bearer abc.def\napi_key=secret\tvalue");

        assertThat(sanitized).isEqualTo("Bearer REDACTED api_key=REDACTED value");
    }

    @Test
    void usesTheRootCause() {
        Throwable failure = new IllegalStateException(
                "outer", new IllegalArgumentException("connection refused"));

        assertThat(ErrorSanitizer.rootCauseMessage(failure))
                .isEqualTo("IllegalArgumentException: connection refused");
    }
}
