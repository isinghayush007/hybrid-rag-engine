package io.github.isinghayush007.hybridrag.rerank;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rag.cohere")
public record CohereProperties(
        @DefaultValue("") String apiKey,
        @DefaultValue("https://api.cohere.com/v2") String baseUrl,
        @DefaultValue("rerank-v3.5") String model,
        @DefaultValue("5") int topN,
        @DefaultValue("4000") int timeoutMillis) {

    private static final String DEFAULT_BASE_URL = "https://api.cohere.com/v2";

    public CohereProperties {
        if (apiKey == null) {
            apiKey = "";
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_BASE_URL;
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Cohere model must not be blank");
        }
        if (topN < 1) {
            throw new IllegalArgumentException("Cohere topN must be positive");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("Cohere timeoutMillis must be positive");
        }
    }

    @Override
    public String toString() {
        return "CohereProperties[apiKey=" + (apiKey.isBlank() ? "" : "REDACTED")
                + ", baseUrl=" + baseUrl + ", model=" + model + ", topN=" + topN
                + ", timeoutMillis=" + timeoutMillis + "]";
    }
}