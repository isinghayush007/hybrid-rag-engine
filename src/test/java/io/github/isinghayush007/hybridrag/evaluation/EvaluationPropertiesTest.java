package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class EvaluationPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void evaluationIsDisabledByDefault() {
        contextRunner.run(context -> {
            EvaluationProperties properties = context.getBean(EvaluationProperties.class);
            assertThat(properties.enabled()).isFalse();
            assertThat(properties.corpusPath()).isEqualTo("./data/evaluation/corpus");
            assertThat(properties.goldenPath()).isEqualTo("./data/evaluation/golden.jsonl");
            assertThat(properties.outputPath()).isEqualTo("./data/evaluation/output");
            assertThat(properties.repeatCount()).isEqualTo(1);
            assertThat(properties.candidateDepth()).isEqualTo(20);
            assertThat(properties.metricDepth()).isEqualTo(10);
            assertThat(properties.baselineLucenePath())
                    .isEqualTo("./data/evaluation/lucene-fixed-baseline");
            assertThat(properties.baselineQdrantCollection())
                    .isEqualTo("evaluation_fixed_baseline_v1");
            assertThat(properties.rebuild()).isFalse();
            assertThat(properties.confirmPaidRun()).isFalse();
        });
    }

    @Test
    void bindsEvaluationOverrides() {
        contextRunner
                .withPropertyValues(
                        "rag.evaluation.enabled=true",
                        "rag.evaluation.repeat-count=3",
                        "rag.evaluation.candidate-depth=25",
                        "rag.evaluation.metric-depth=5",
                        "rag.evaluation.baseline-lucene-path=/tmp/baseline-lucene",
                        "rag.evaluation.baseline-qdrant-collection=baseline_collection",
                        "rag.evaluation.rebuild=true",
                        "rag.evaluation.confirm-paid-run=true")
                .run(context -> {
                    EvaluationProperties properties = context.getBean(EvaluationProperties.class);
                    assertThat(properties.enabled()).isTrue();
                    assertThat(properties.repeatCount()).isEqualTo(3);
                    assertThat(properties.candidateDepth()).isEqualTo(25);
                    assertThat(properties.metricDepth()).isEqualTo(5);
                    assertThat(properties.baselineLucenePath()).isEqualTo("/tmp/baseline-lucene");
                    assertThat(properties.baselineQdrantCollection())
                            .isEqualTo("baseline_collection");
                    assertThat(properties.rebuild()).isTrue();
                    assertThat(properties.confirmPaidRun()).isTrue();
                });
    }

    @Test
    void rejectsInvalidDepths() {
        contextRunner
                .withPropertyValues("rag.evaluation.candidate-depth=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EvaluationProperties.class)
    static class TestConfig {
    }
}