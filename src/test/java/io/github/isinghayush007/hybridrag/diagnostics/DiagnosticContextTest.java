package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class DiagnosticContextTest {

    @Test
    void aggregatesOverlappingCallsAsWallClockTime() {
        AtomicLong now = new AtomicLong(1_000);
        DiagnosticContext diagnostics = new DiagnosticContext(now::get);
        DownstreamCallTracker lucene = diagnostics.downstreamCall("lucene");
        lucene.start();
        now.addAndGet(40);

        DownstreamCallTracker qdrant = diagnostics.downstreamCall("qdrant");
        qdrant.start();
        now.addAndGet(40);
        lucene.end();
        now.addAndGet(20);
        qdrant.end();

        Map<String, String> snapshot = diagnostics.snapshot();

        assertThat(snapshot)
                .containsEntry("status", DiagnosticContext.SUCCESS)
                .containsEntry("total-latency-ms", "100")
                .containsEntry("downstream-latency-ms", "100")
                .containsEntry("service-overhead-ms", "0")
                .containsEntry("downstream-lucene-calls", "1")
                .containsEntry("downstream-qdrant-calls", "1")
                .containsEntry("downstream-qdrant-max-ms", "60")
                .containsEntry("downstream-qdrant-total-ms", "60")
                .containsEntry("downstream-qdrant-failures", "0");
    }

    @Test
    void countsInFlightCallsAndDerivesPartialSuccess() {
        AtomicLong now = new AtomicLong(5_000);
        DiagnosticContext diagnostics = new DiagnosticContext(now::get);
        DownstreamCallTracker success = diagnostics.downstreamCall("lucene");
        success.start();
        now.addAndGet(10);
        success.end();

        DownstreamCallTracker failure = diagnostics.downstreamCall("qdrant");
        failure.start();
        failure.fail("HTTP 503");
        now.addAndGet(25);

        Map<String, String> snapshot = diagnostics.snapshot();

        assertThat(snapshot)
                .containsEntry("status", DiagnosticContext.PARTIAL_SUCCESS)
                .containsEntry("total-latency-ms", "35")
                .containsEntry("downstream-latency-ms", "35")
                .containsEntry("downstream-qdrant-calls", "1")
                .containsEntry("downstream-qdrant-failures", "1")
                .containsEntry("downstream-qdrant-max-ms", "25")
                .containsEntry("downstream-qdrant-errors", "HTTP 503");
    }

    @Test
    void firstFailureWins() {
        DownstreamCallTracker tracker = new DiagnosticContext().downstreamCall("claude");

        tracker.fail(null);
        tracker.fail("HTTP 500");
        tracker.fail("unreadable body");

        assertThat(tracker.getError()).isEqualTo("HTTP 500");
    }

    @Test
    void recordCapturesRootCauseAndRethrows() {
        DiagnosticContext diagnostics = new DiagnosticContext();

        assertThatThrownBy(() -> diagnostics.record("redis", () -> {
            throw new IllegalStateException("outer", new IllegalArgumentException("redis down"));
        })).isInstanceOf(IllegalStateException.class);

        DownstreamCallTracker call = diagnostics.getStartedDownstreamCalls().getFirst();
        assertThat(call.isDone()).isTrue();
        assertThat(call.getError()).isEqualTo("IllegalArgumentException: redis down");
    }

    @Test
    void addSkipsNullValues() {
        DiagnosticContext diagnostics = new DiagnosticContext();

        diagnostics.add("present", 1);
        diagnostics.add("absent", null);
        diagnostics.statusIfAbsent(DiagnosticContext.SUCCESS);
        diagnostics.statusIfAbsent(DiagnosticContext.FAILURE);

        assertThat(diagnostics.snapshot())
                .containsEntry("present", "1")
                .containsEntry("status", DiagnosticContext.SUCCESS)
                .doesNotContainKey("absent");
    }
}
