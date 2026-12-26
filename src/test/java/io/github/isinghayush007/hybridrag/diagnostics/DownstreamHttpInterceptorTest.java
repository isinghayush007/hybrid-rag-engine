package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

class DownstreamHttpInterceptorTest {

    private final DownstreamHttpInterceptor interceptor = new DownstreamHttpInterceptor();

    @Test
    void errorStatusFailsAndEndsTheCall() throws IOException {
        DiagnosticContext diagnostics = new DiagnosticContext();
        DownstreamCallTracker tracker = diagnostics.downstreamCall("qdrant");
        MockClientHttpRequest request = new MockClientHttpRequest(
                HttpMethod.POST, URI.create("http://localhost/collections"));
        request.getAttributes().put(DownstreamHttpInterceptor.DOWNSTREAM_CALL_TRACKER, tracker);
        MockClientHttpResponse response =
                new MockClientHttpResponse(new byte[0], HttpStatus.SERVICE_UNAVAILABLE);

        ClientHttpResponse actual = interceptor.intercept(request, new byte[0], (req, body) -> response);

        assertThat(actual).isSameAs(response);
        assertThat(tracker.isDone()).isTrue();
        assertThat(tracker.getError()).isEqualTo("HTTP 503");
        assertThat(diagnostics.snapshot())
                .containsEntry("downstream-qdrant-calls", "1")
                .containsEntry("downstream-qdrant-failures", "1");
    }

    @Test
    void transportFailureIsRecordedAndRethrown() {
        DownstreamCallTracker tracker = new DiagnosticContext().downstreamCall("openai");
        MockClientHttpRequest request = new MockClientHttpRequest(
                HttpMethod.POST, URI.create("http://localhost/embeddings"));
        request.getAttributes().put(DownstreamHttpInterceptor.DOWNSTREAM_CALL_TRACKER, tracker);

        assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], (req, body) -> {
            throw new IOException("connection refused");
        })).isInstanceOf(IOException.class);

        assertThat(tracker.isDone()).isTrue();
        assertThat(tracker.getError()).isEqualTo("IOException: connection refused");
    }

    @Test
    void callWithoutTrackerPassesThroughUntouched() throws IOException {
        AtomicBoolean called = new AtomicBoolean();
        MockClientHttpRequest request = new MockClientHttpRequest(
                HttpMethod.GET, URI.create("http://localhost/health"));
        MockClientHttpResponse response = new MockClientHttpResponse(new byte[0], HttpStatus.OK);

        ClientHttpResponse actual = interceptor.intercept(request, new byte[0], (req, body) -> {
            called.set(true);
            return response;
        });

        assertThat(called).isTrue();
        assertThat(actual).isSameAs(response);
    }
}
