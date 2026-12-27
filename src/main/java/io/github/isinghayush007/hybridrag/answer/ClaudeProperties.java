package io.github.isinghayush007.hybridrag.answer;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rag.claude")
public record ClaudeProperties(
        @DefaultValue("") String apiKey,
        @DefaultValue("https://api.anthropic.com") String baseUrl,
        @DefaultValue("claude-sonnet-5-6") String model,
        @DefaultValue("1200") int maxTokens,
        @DefaultValue("30000") long timeoutMillis) {

    public ClaudeProperties {
        if (apiKey == null) {
            apiKey = "";
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://api.anthropic.com";
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Claude model must not be blank");
        }
        if (maxTokens < 1) {
            throw new IllegalArgumentException("Claude max tokens must be positive");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("Claude timeout must be positive");
        }
    }
}