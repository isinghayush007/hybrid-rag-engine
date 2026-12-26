package io.github.isinghayush007.hybridrag.diagnostics;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RequestDiagnosticsFilter extends OncePerRequestFilter {

    public static final String DIAGNOSTIC_CONTEXT_ATTRIBUTE =
            RequestDiagnosticsFilter.class.getName() + ".diagnosticContext";

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestDiagnosticsFilter.class);

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        DiagnosticContext diagnostics = new DiagnosticContext();
        DiagnosticContextHolder.set(diagnostics);
        request.setAttribute(DIAGNOSTIC_CONTEXT_ATTRIBUTE, diagnostics);
        try {
            filterChain.doFilter(request, response);
            if (response.getStatus() >= 400) {
                diagnostics.statusIfAbsent(DiagnosticContext.FAILURE);
                diagnostics.error("HTTP " + response.getStatus());
            } else {
                diagnostics.statusIfAbsent(DiagnosticContext.SUCCESS);
            }
        } catch (IOException | ServletException | RuntimeException exception) {
            diagnostics.status(DiagnosticContext.FAILURE);
            diagnostics.error(ErrorSanitizer.rootCauseMessage(exception));
            throw exception;
        } finally {
            try {
                diagnostics.add("http-method", request.getMethod());
                diagnostics.add("http-status", response.getStatus());
                LOGGER.info("request-diagnostics {}", diagnostics.snapshot());
            } catch (RuntimeException loggingFailure) {
                LOGGER.warn("Unable to write request diagnostics", loggingFailure);
            } finally {
                DiagnosticContextHolder.clear();
            }
        }
    }
}
