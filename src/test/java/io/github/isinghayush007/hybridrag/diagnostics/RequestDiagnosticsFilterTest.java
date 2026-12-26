package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestDiagnosticsFilterTest {

    private final RequestDiagnosticsFilter filter = new RequestDiagnosticsFilter();

    @Test
    void setsRequestScopedContextAndClearsTheThread() throws Exception {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/ask");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            captured.set(DiagnosticContextHolder.current());
            ((MockHttpServletResponse) res).setStatus(200);
        });

        assertThat(captured.get()).isNotNull();
        assertThat(request.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE))
                .isSameAs(captured.get());
        assertThat(captured.get().snapshot()).containsEntry("status", DiagnosticContext.SUCCESS);
        assertThat(DiagnosticContextHolder.current()).isNull();
    }

    @Test
    void doesNotOverwriteAnExplicitPartialSuccess() throws Exception {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/documents");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            captured.set(DiagnosticContextHolder.current());
            captured.get().status(DiagnosticContext.PARTIAL_SUCCESS);
        });

        assertThat(captured.get().snapshot()).containsEntry("status", DiagnosticContext.PARTIAL_SUCCESS);
    }

    @Test
    void recordsFailureAndClearsTheThreadWhenTheChainThrows() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/ask");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            captured.set(DiagnosticContextHolder.current());
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(captured.get().snapshot())
                .containsEntry("status", DiagnosticContext.FAILURE)
                .containsEntry("error", "IllegalStateException: boom");
        assertThat(DiagnosticContextHolder.current()).isNull();
    }
}
