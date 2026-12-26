package io.github.isinghayush007.hybridrag.diagnostics;

public final class DiagnosticContextHolder {

    private static final ThreadLocal<DiagnosticContext> CURRENT = new ThreadLocal<>();

    private DiagnosticContextHolder() {
    }

    public static DiagnosticContext current() {
        return CURRENT.get();
    }

    public static void set(DiagnosticContext context) {
        CURRENT.set(context);
    }

    public static void clear() {
        CURRENT.remove();
    }
}
