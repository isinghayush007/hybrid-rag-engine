package io.github.isinghayush007.hybridrag.evaluation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Independent judge pinning. The judge shares the Claude connection but never inherits the
 * production answer model, token budget, or prompt.
 */
@ConfigurationProperties("rag.evaluation.judge")
public record EvaluationJudgeProperties(
        @DefaultValue("claude-sonnet-5-6") String model,
        @DefaultValue("600") int maxTokens,
        @DefaultValue("evaluation/judge-prompt-v1.txt") String promptResource) {

    public static final String DEFAULT_PROMPT_RESOURCE = "evaluation/judge-prompt-v1.txt";

    public EvaluationJudgeProperties {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Judge model must not be blank");
        }
        if (maxTokens < 1) {
            throw new IllegalArgumentException("Judge max tokens must be positive");
        }
        if (promptResource == null || promptResource.isBlank()) {
            promptResource = DEFAULT_PROMPT_RESOURCE;
        }
    }
}