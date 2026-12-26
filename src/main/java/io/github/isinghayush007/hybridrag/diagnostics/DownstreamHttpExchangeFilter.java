package io.github.isinghayush007.hybridrag.diagnostics;

import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

/**
 * Records the downstream tracker placed on a request as an attribute. Calls without a tracker pass
 * through untouched; transport failures and HTTP status >= 300 fail the tracker.
 */
@Component
public class DownstreamHttpExchangeFilter implements ExchangeFilterFunction {

    public static final String DOWNSTREAM_CALL_TRACKER = "hybridrag.downstreamCallTracker";
    private static final int HTTP_ERROR_STATUS = 300;

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        DownstreamCallTracker tracker =
                (DownstreamCallTracker) request.attributes().get(DOWNSTREAM_CALL_TRACKER);
        if (tracker == null) {
            return Mono.defer(() -> next.exchange(request));
        }

        return Mono.defer(() -> {
                    tracker.start();
                    return next.exchange(request);
                })
                .doOnNext(response -> {
                    if (response.statusCode().value() >= HTTP_ERROR_STATUS) {
                        tracker.fail("HTTP " + response.statusCode().value());
                    }
                })
                .doOnError(exception -> tracker.fail(ErrorSanitizer.rootCauseMessage(exception)))
                .doFinally(signal -> tracker.end());
    }
}