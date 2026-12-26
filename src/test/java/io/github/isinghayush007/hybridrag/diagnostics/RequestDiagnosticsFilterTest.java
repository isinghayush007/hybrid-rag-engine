package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RequestDiagnosticsFilterTest {

    private final RequestDiagnosticsFilter filter = new RequestDiagnosticsFilter();

    @Test
    void setsRequestScopedContextOnExchange() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/v1/ask"));
        WebFilterChain chain = current -> {
            captured.set(current.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE));
            current.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().snapshot()).containsEntry("status", DiagnosticContext.SUCCESS);
    }

    @Test
    void doesNotOverwriteAnExplicitPartialSuccess() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/v1/documents"));
        WebFilterChain chain = current -> {
            captured.set(current.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE));
            captured.get().status(DiagnosticContext.PARTIAL_SUCCESS);
            current.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(captured.get().snapshot())
                .containsEntry("status", DiagnosticContext.PARTIAL_SUCCESS);
    }

    @Test
    void recordsCancellationWithoutFabricatingAnHttpStatus() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/v1/ask"));
        WebFilterChain chain = current -> {
            captured.set(current.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE));
            return Mono.never();
        };

        Disposable subscription = filter.filter(exchange, chain).subscribe();
        subscription.dispose();

        assertThat(captured.get().snapshot())
                .containsEntry("status", DiagnosticContext.FAILURE)
                .containsEntry("error", "Request cancelled")
                .doesNotContainKey("http-status");
    }

    @Test
    void honorsResponseStatusSetBeforeError() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/v1/ask"));
        WebFilterChain chain = current -> {
            captured.set(current.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE));
            current.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
            return Mono.error(new IllegalStateException("boom"));
        };

        StepVerifier.create(filter.filter(exchange, chain))
                .expectError(IllegalStateException.class)
                .verify();

        assertThat(captured.get().snapshot())
                .containsEntry("status", DiagnosticContext.FAILURE)
                .containsEntry("http-status", "503")
                .containsEntry("error", "IllegalStateException: boom");
    }

    @Test
    void recordsFailureWhenTheChainErrors() {
        AtomicReference<DiagnosticContext> captured = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/v1/ask"));
        WebFilterChain chain = current -> {
            captured.set(current.getAttribute(RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE));
            return Mono.error(new IllegalStateException("boom"));
        };

        StepVerifier.create(filter.filter(exchange, chain))
                .expectError(IllegalStateException.class)
                .verify();

        assertThat(captured.get().snapshot())
                .containsEntry("status", DiagnosticContext.FAILURE)
                .containsEntry("error", "IllegalStateException: boom");
    }
}