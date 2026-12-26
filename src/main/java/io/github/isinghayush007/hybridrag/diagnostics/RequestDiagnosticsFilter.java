package io.github.isinghayush007.hybridrag.diagnostics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

@Component
public class RequestDiagnosticsFilter implements WebFilter {

    public static final String DIAGNOSTIC_CONTEXT_ATTRIBUTE =
            RequestDiagnosticsFilter.class.getName() + ".diagnosticContext";

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestDiagnosticsFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        DiagnosticContext diagnostics = new DiagnosticContext();
        exchange.getAttributes().put(DIAGNOSTIC_CONTEXT_ATTRIBUTE, diagnostics);
        return Mono.defer(() -> chain.filter(exchange))
                .doOnError(exception -> {
                    diagnostics.status(DiagnosticContext.FAILURE);
                    diagnostics.error(ErrorSanitizer.rootCauseMessage(exception));
                })
                .doFinally(signal -> logDiagnostics(exchange, diagnostics, signal));
    }

    private void logDiagnostics(
            ServerWebExchange exchange, DiagnosticContext diagnostics, SignalType signal) {
        try {
            if (signal == SignalType.CANCEL) {
                diagnostics.statusIfAbsent(DiagnosticContext.FAILURE);
                diagnostics.error("Request cancelled");
                diagnostics.add("http-method", exchange.getRequest().getMethod());
                LOGGER.info("request-diagnostics {}", diagnostics.snapshot());
                return;
            }
            int statusCode = statusCode(exchange, signal);
            if (statusCode >= 400) {
                diagnostics.statusIfAbsent(DiagnosticContext.FAILURE);
                diagnostics.error("HTTP " + statusCode);
            } else {
                diagnostics.statusIfAbsent(DiagnosticContext.SUCCESS);
            }
            diagnostics.add("http-method", exchange.getRequest().getMethod());
            diagnostics.add("http-status", statusCode);
            LOGGER.info("request-diagnostics {}", diagnostics.snapshot());
        } catch (RuntimeException loggingFailure) {
            LOGGER.warn("Unable to write request diagnostics", loggingFailure);
        }
    }

    private static int statusCode(ServerWebExchange exchange, SignalType signal) {
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        if (statusCode != null) {
            return statusCode.value();
        }
        return signal == SignalType.ON_COMPLETE ? 200 : 500;
    }
}