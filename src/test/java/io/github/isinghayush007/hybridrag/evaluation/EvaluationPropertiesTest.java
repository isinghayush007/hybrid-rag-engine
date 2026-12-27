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
            assertThat(properties.corpusManifestPath())
                    .isEqualTo("evaluation/corpus-v1.json");
            assertThat(properties.goldenSeedPath())
                    .isEqualTo("evaluation/golden-seed-v1.jsonl");
            assertThat(properties.headingGoldenPath())
                    .isEqualTo("evaluation/golden-heading.jsonl");
            assertThat(properties.fixedGoldenPath())
                    .isEqualTo("evaluation/golden-fixed.jsonl");
            assertThat(properties.goldenManifestPath())
                    .isEqualTo("evaluation/golden-manifest.json");
            assertThat(properties.retrievers())
                    .isEqualTo("fixed-hybrid,bm25,dense,hybrid,hybrid-rerank");
            assertThat(properties.answerPathEnabled()).isTrue();
            assertThat(properties.materializeGolden()).isFalse();
            assertThat(properties.verifyGoldenOnly()).isFalse();
            assertThat(properties.judgeModel()).isEqualTo("claude-sonnet-5-6");
            assertThat(properties.judgeMaxTokens()).isEqualTo(600);
            assertThat(properties.judgePromptResource())
                    .isEqualTo("evaluation/judge-prompt-v1.txt");
            assertThat(properties.modelPrices()).isEmpty();
            assertThat(properties.cohereUsdPerQuery()).isZero();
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
    void bindsRunnerSelectionAndCostOverrides() {
        contextRunner
                .withPropertyValues(
                        "rag.evaluation.corpus-manifest-path=/tmp/corpus.json",
                        "rag.evaluation.golden-seed-path=/tmp/seed.jsonl",
                        "rag.evaluation.heading-golden-path=/tmp/heading.jsonl",
                        "rag.evaluation.fixed-golden-path=/tmp/fixed.jsonl",
                        "rag.evaluation.golden-manifest-path=/tmp/golden-manifest.json",
                        "rag.evaluation.retrievers=bm25,hybrid",
                        "rag.evaluation.answer-path-enabled=false",
                        "rag.evaluation.materialize-golden=true",
                        "rag.evaluation.verify-golden-only=true",
                        "rag.evaluation.judge-model=judge-model",
                        "rag.evaluation.judge-max-tokens=123",
                        "rag.evaluation.judge-prompt-resource=prompts/judge.txt",
                        "rag.evaluation.cohere-usd-per-query=0.25",
                        "rag.evaluation.model-prices[judge-model].input-usd-per-million-tokens=3.0",
                        "rag.evaluation.model-prices[judge-model].output-usd-per-million-tokens=15.0")
                .run(context -> {
                    EvaluationProperties properties = context.getBean(EvaluationProperties.class);
                    assertThat(properties.corpusManifestPath()).isEqualTo("/tmp/corpus.json");
                    assertThat(properties.goldenSeedPath()).isEqualTo("/tmp/seed.jsonl");
                    assertThat(properties.headingGoldenPath()).isEqualTo("/tmp/heading.jsonl");
                    assertThat(properties.fixedGoldenPath()).isEqualTo("/tmp/fixed.jsonl");
                    assertThat(properties.goldenManifestPath())
                            .isEqualTo("/tmp/golden-manifest.json");
                    assertThat(properties.retrievers()).isEqualTo("bm25,hybrid");
                    assertThat(properties.answerPathEnabled()).isFalse();
                    assertThat(properties.materializeGolden()).isTrue();
                    assertThat(properties.verifyGoldenOnly()).isTrue();
                    assertThat(properties.judgeModel()).isEqualTo("judge-model");
                    assertThat(properties.judgeMaxTokens()).isEqualTo(123);
                    assertThat(properties.judgePromptResource()).isEqualTo("prompts/judge.txt");
                    assertThat(properties.cohereUsdPerQuery()).isEqualTo(0.25);
                    assertThat(properties.modelPrices()).containsKey("judge-model");
                    assertThat(properties.modelPrices().get("judge-model"))
                            .isEqualTo(new ModelPrice(3.0, 15.0));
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