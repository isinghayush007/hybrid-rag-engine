package io.github.isinghayush007.hybridrag.answer;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.Timeout;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.TextBlock;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.anthropic.models.messages.Usage;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Generates grounded answers through the official Anthropic Java SDK. */
@Component
public class ClaudeAnswerClient implements AutoCloseable {

    private final AnthropicClient client;
    private final String model;
    private final int maxTokens;

    public ClaudeAnswerClient(ClaudeProperties properties) {
        this.model = properties.model();
        this.maxTokens = properties.maxTokens();
        this.client = properties.apiKey().isBlank() ? null : createClient(properties);
    }

    public Mono<GeneratedAnswer> generate(String systemPrompt, String userPrompt) {
        return generate(model, maxTokens, systemPrompt, userPrompt);
    }

    /**
     * Generates with caller-pinned model and token budget. Used by offline evaluation so the
     * judge can be pinned independently of the production answer configuration.
     */
    public Mono<GeneratedAnswer> generate(
            String model, int maxTokens, String systemPrompt, String userPrompt) {
        if (client == null) {
            return Mono.error(new ClaudeAnswerException("Claude API key is not configured"));
        }
        return attempt(model, maxTokens, systemPrompt, userPrompt)
                .onErrorResume(error -> {
                    if (!isRetryable(error)) {
                        return Mono.error(toAnswerException(error));
                    }
                    return attempt(model, maxTokens, systemPrompt, userPrompt)
                            .onErrorMap(this::toAnswerException);
                });
    }

    private Mono<GeneratedAnswer> attempt(
            String model, int maxTokens, String systemPrompt, String userPrompt) {
        return Mono.fromCallable(() -> requestAnswer(model, maxTokens, systemPrompt, userPrompt))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private GeneratedAnswer requestAnswer(
            String model, int maxTokens, String systemPrompt, String userPrompt) {
        MessageCreateParams request = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .system(systemPrompt)
                .addUserMessage(userPrompt)
                .thinking(ThinkingConfigAdaptive.builder().build())
                .build();
        Message message = client.messages().create(request);
        String text = message.content().stream()
                .filter(ContentBlock::isText)
                .map(ContentBlock::asText)
                .map(TextBlock::text)
                .collect(Collectors.joining());
        Usage usage = message.usage();
        return new GeneratedAnswer(text, message.model().asString(), usage.inputTokens(), usage.outputTokens());
    }

    private boolean isRetryable(Throwable error) {
        AnthropicServiceException serviceException = findCause(error, AnthropicServiceException.class);
        if (serviceException == null) {
            return false;
        }
        int status = serviceException.statusCode();
        return status == 429 || status >= 500 && status <= 599;
    }

    private ClaudeAnswerException toAnswerException(Throwable error) {
        if (error instanceof ClaudeAnswerException answerException) {
            return answerException;
        }
        AnthropicServiceException serviceException = findCause(error, AnthropicServiceException.class);
        if (serviceException != null) {
            return new ClaudeProviderException(serviceException.statusCode());
        }
        if (isTimeout(error)) {
            return new ClaudeTimeoutException();
        }
        if (error instanceof AnthropicIoException || findCause(error, IOException.class) != null) {
            return new ClaudeAnswerException("Claude connection failed");
        }
        return new ClaudeAnswerException("Claude answer generation failed");
    }

    private boolean isTimeout(Throwable error) {
        return findCause(error, SocketTimeoutException.class) != null
                || findCause(error, HttpTimeoutException.class) != null
                || findCause(error, TimeoutException.class) != null
                || findCause(error, java.io.InterruptedIOException.class) != null;
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Throwable current = error;
        while (current != null) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return null;
    }

    private static AnthropicClient createClient(ClaudeProperties properties) {
        Duration timeout = Duration.ofMillis(properties.timeoutMillis());
        Timeout sdkTimeout = Timeout.builder()
                .connect(timeout)
                .read(timeout)
                .write(timeout)
                .request(timeout)
                .build();
        return AnthropicOkHttpClient.builder()
                .apiKey(properties.apiKey())
                .baseUrl(properties.baseUrl())
                .putHeader("X-Api-Key", properties.apiKey())
                .maxRetries(0)
                .timeout(sdkTimeout)
                .build();
    }

    @Override
    public void close() {
        if (client != null) {
            client.close();
        }
    }
}