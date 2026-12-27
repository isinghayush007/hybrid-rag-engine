package io.github.isinghayush007.hybridrag.answer;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rag.answer")
public record GroundedAnswerProperties(
        @DefaultValue("0.0") double evidenceThreshold,
        @DefaultValue("1.0") double citationCoverageThreshold) {

    public GroundedAnswerProperties {
        if (evidenceThreshold < 0.0 || evidenceThreshold > 1.0) {
            throw new IllegalArgumentException("Evidence threshold must be between 0 and 1");
        }
        if (citationCoverageThreshold < 0.0 || citationCoverageThreshold > 1.0) {
            throw new IllegalArgumentException("Citation coverage threshold must be between 0 and 1");
        }
    }
}