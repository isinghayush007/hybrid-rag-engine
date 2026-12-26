package io.github.isinghayush007.hybridrag.diagnostics;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

/**
 * Records the downstream tracker placed on a request as an attribute. Calls without a tracker pass
 * through untouched; transport failures and HTTP status >= 300 fail the tracker.
 */
@Component
public class DownstreamHttpInterceptor implements ClientHttpRequestInterceptor {

    public static final String DOWNSTREAM_CALL_TRACKER = "hybridrag.downstreamCallTracker";
    private static final int HTTP_ERROR_STATUS = 300;

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        DownstreamCallTracker tracker =
                (DownstreamCallTracker) request.getAttributes().get(DOWNSTREAM_CALL_TRACKER);
        if (tracker == null) {
            return execution.execute(request, body);
        }

        tracker.start();
        try {
            ClientHttpResponse response = execution.execute(request, body);
            if (response.getStatusCode().value() >= HTTP_ERROR_STATUS) {
                tracker.fail("HTTP " + response.getStatusCode().value());
            }
            return response;
        } catch (IOException | RuntimeException exception) {
            tracker.fail(ErrorSanitizer.rootCauseMessage(exception));
            throw exception;
        }
        finally {
            tracker.end();
        }
    }
}
