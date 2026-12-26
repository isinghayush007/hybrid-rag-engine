package io.github.isinghayush007.hybridrag.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.test.StepVerifier;

class DownstreamHttpExchangeFilterTest {

    private final DownstreamHttpExchangeFilter filter = new DownstreamHttpExchangeFilter();

    @Test
    void errorStatusFailsAndEndsTheCall() {
        DiagnosticContext diagnostics = new DiagnosticContext();
        DownstreamCallTracker tracker = diagnostics.downstreamCall("qdrant");
        ClientRequest request = ClientRequest.create(
                        HttpMethod.POST, URI.create("http://localhost/collections"))
                .attribute(DownstreamHttpExchangeFilter.DOWNSTREAM_CALL_TRACKER, tracker)
                .build();
        ExchangeFunction exchange = req ->
                reactor.core.publisher.Mono.just(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build());

        StepVerifier.create(filter.filter(request, exchange))
                .assertNext(response -> assertThat(response.statusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                .verifyComplete();

        assertThat(tracker.isDone()).isTrue();
        assertThat(tracker.getError()).isEqualTo("HTTP 503");
        assertThat(diagnostics.snapshot())
                .containsEntry("downstream-qdrant-calls", "1")
                .containsEntry("downstream-qdrant-failures", "1");
    }

    @Test
    void transportFailureIsRecordedAndRethrown() {
        DownstreamCallTracker tracker = new DiagnosticContext().downstreamCall("openai");
        ClientRequest request = ClientRequest.create(
                        HttpMethod.POST, URI.create("http://localhost/embeddings"))
                .attribute(DownstreamHttpExchangeFilter.DOWNSTREAM_CALL_TRACKER, tracker)
                .build();
        ExchangeFunction exchange = req -> reactor.core.publisher.Mono.error(
                new IOException("connection refused"));

        StepVerifier.create(filter.filter(request, exchange))
                .expectError(IOException.class)
                .verify();

        assertThat(tracker.isDone()).isTrue();
        assertThat(tracker.getError()).isEqualTo("IOException: connection refused");
    }

    @Test
    void synchronousExchangeFailureFailsAndEndsTheCall() {
        DownstreamCallTracker tracker = new DiagnosticContext().downstreamCall("qdrant");
        ClientRequest request = ClientRequest.create(
                        HttpMethod.POST, URI.create("http://localhost/collections"))
                .attribute(DownstreamHttpExchangeFilter.DOWNSTREAM_CALL_TRACKER, tracker)
                .build();
        ExchangeFunction exchange = req -> {
            throw new IllegalStateException("boom");
        };

        StepVerifier.create(filter.filter(request, exchange))
                .expectError(IllegalStateException.class)
                .verify();

        assertThat(tracker.isStarted()).isTrue();
        assertThat(tracker.isDone()).isTrue();
        assertThat(tracker.getError()).isEqualTo("IllegalStateException: boom");
    }

    @Test
    void callWithoutTrackerPassesThroughUntouched() {
        AtomicBoolean called = new AtomicBoolean();
        ClientRequest request = ClientRequest.create(
                        HttpMethod.GET, URI.create("http://localhost/health"))
                .build();
        ExchangeFunction exchange = req -> {
            called.set(true);
            return reactor.core.publisher.Mono.just(ClientResponse.create(HttpStatus.OK).build());
        };

        StepVerifier.create(filter.filter(request, exchange))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(called).isTrue();
    }
}