package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EvaluationRetrieverSelectionTest {

    @Test
    void parsesCommandNamesInOrder() {
        EvaluationRetrieverSelection selection = EvaluationRetrieverSelection.parse(
                "bm25,dense,hybrid,hybrid-rerank,fixed-hybrid");

        assertThat(selection.modes()).containsExactly(
                RetrievalMode.BM25_ONLY,
                RetrievalMode.DENSE_ONLY,
                RetrievalMode.HYBRID_RRF,
                RetrievalMode.HYBRID_RRF_RERANK,
                RetrievalMode.FIXED_SIZE_BASELINE);
        assertThat(selection.requiresEmbeddings()).isTrue();
        assertThat(selection.requiresRerank()).isTrue();
        assertThat(selection.requiresBaselineIndex()).isTrue();
    }

    @Test
    void bm25OnlyNeedsNoHostedCapabilities() {
        EvaluationRetrieverSelection selection = EvaluationRetrieverSelection.parse("bm25");

        assertThat(selection.modes()).containsExactly(RetrievalMode.BM25_ONLY);
        assertThat(selection.requiresEmbeddings()).isFalse();
        assertThat(selection.requiresRerank()).isFalse();
        assertThat(selection.requiresBaselineIndex()).isFalse();
        assertThat(selection.requiresExactBaseline()).isFalse();
    }

    @Test
    void acceptsModeIdsAndRejectsDuplicatesAndUnknownNames() {
        assertThat(EvaluationRetrieverSelection.parse("bm25-only,hybrid-rrf").modes())
                .containsExactly(RetrievalMode.BM25_ONLY, RetrievalMode.HYBRID_RRF);
        assertThatThrownBy(() -> EvaluationRetrieverSelection.parse("bm25,bm25"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate");
        assertThatThrownBy(() -> EvaluationRetrieverSelection.parse("unknown"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown retriever");
        assertThatThrownBy(() -> EvaluationRetrieverSelection.parse(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}