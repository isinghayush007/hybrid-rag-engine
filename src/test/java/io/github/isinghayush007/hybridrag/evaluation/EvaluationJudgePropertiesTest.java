package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EvaluationJudgePropertiesTest {

    @Test
    void defaultsPromptResourceWhenItIsMissing() {
        EvaluationJudgeProperties properties =
                new EvaluationJudgeProperties("judge-model", 321, null);

        assertThat(properties.model()).isEqualTo("judge-model");
        assertThat(properties.maxTokens()).isEqualTo(321);
        assertThat(properties.promptResource())
                .isEqualTo(EvaluationJudgeProperties.DEFAULT_PROMPT_RESOURCE);
    }

    @Test
    void rejectsBlankModelAndNonPositiveBudget() {
        assertThatThrownBy(() -> new EvaluationJudgeProperties(" ", 1, "prompt.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvaluationJudgeProperties("model", 0, "prompt.txt"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}