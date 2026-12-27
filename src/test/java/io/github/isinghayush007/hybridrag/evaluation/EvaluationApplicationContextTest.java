package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.profiles.active=evaluation")
class EvaluationApplicationContextTest extends PostgresIntegrationTestBase {

    @Autowired
    private EvaluationProperties properties;

    @Autowired
    private EvaluationRetriever retriever;

    @Autowired
    private EvaluationRunner runner;

    @Test
    void evaluationProfileStartsTheExistingAppWithoutEnablingEvaluation() {
        assertThat(properties.enabled()).isFalse();
        assertThat(properties.candidateDepth()).isEqualTo(20);
        assertThat(properties.metricDepth()).isEqualTo(10);
        assertThat(properties.corpusManifestPath())
                .isEqualTo("evaluation/corpus-v1.json");
        assertThat(properties.goldenSeedPath())
                .isEqualTo("evaluation/golden-seed-v1.jsonl");
        assertThat(runner).isInstanceOf(DefaultEvaluationRunner.class);
        assertThat(retriever.baselineLucenePath())
                .isEqualTo("./data/evaluation/lucene-fixed-baseline");
        assertThat(retriever.baselineQdrantCollection())
                .isEqualTo("evaluation_fixed_baseline_v1");
    }
}