package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class CitationValidatorTest {

    private static final String CHUNK_ONE = "11111111-1111-1111-1111-111111111111";
    private static final String CHUNK_TWO = "22222222-2222-2222-2222-222222222222";

    private final CitationValidator validator = new CitationValidator();

    @Test
    void acceptsCitationsToRetrievedChunksAndFullCoverage() {
        String answer = "Lucene provides BM25 ranking [" + CHUNK_ONE + "]. "
                + "Qdrant stores dense vectors [" + CHUNK_TWO + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE, CHUNK_TWO), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.citedChunkIds()).containsExactly(CHUNK_ONE, CHUNK_TWO);
        assertThat(result.coverage()).isEqualTo(1.0);
        assertThat(result.error()).isNull();
    }

    @Test
    void rejectsCitationsOutsideTheRetrievedSet() {
        CitationValidator.ValidationResult result = validator.validate(
                "An unsupported claim [" + CHUNK_TWO + "].", Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.error()).contains(CHUNK_TWO).contains("not retrieved");
    }

    @Test
    void rejectsAnswersWithoutCitations() {
        CitationValidator.ValidationResult result = validator.validate(
                "An unsupported claim.", Set.of(CHUNK_ONE), 0.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.error()).contains("did not contain");
    }

    @Test
    void rejectsUncitedSentencesWhenCoverageThresholdIsOne() {
        String answer = "A cited claim [" + CHUNK_ONE + "]. An uncited claim.";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.error()).contains("coverage");
    }

    @Test
    void acceptsPartialCoverageWhenThresholdAllowsIt() {
        String answer = "A cited claim [" + CHUNK_ONE + "]. An uncited claim.";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 0.5);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void countsRepeatedCitationsOnceAndChecksEachLine() {
        String answer = "First cited claim [" + CHUNK_ONE + "][" + CHUNK_ONE + "].\n"
                + "Second cited claim [" + CHUNK_ONE + "]";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.citedChunkIds()).containsExactly(CHUNK_ONE);
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void rejectsBlankAnswers() {
        CitationValidator.ValidationResult result =
                validator.validate("  ", Set.of(CHUNK_ONE), 0.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.error()).contains("empty");
    }

    @Test
    void doesNotCountNumberedListMarkersAsSentences() {
        String answer = "1. Lucene provides BM25 ranking [" + CHUNK_ONE + "].\n"
                + "2. Qdrant stores dense vectors [" + CHUNK_TWO + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE, CHUNK_TWO), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void doesNotSplitDecimalNumbers() {
        String answer = "The relevance score is 0.95 [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void doesNotSplitCommonAbbreviations() {
        String answer = "Use e.g. Lucene for BM25 [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void ignoresMarkdownHeadingsWhenMeasuringCoverage() {
        String answer = "## Retrieval\nLucene provides BM25 ranking [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void attachesCitationsOnTheirOwnLineToThePrecedingSentence() {
        String answer = "Lucene provides BM25 ranking [" + CHUNK_ONE + "].\n[" + CHUNK_ONE + "]";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void doesNotLetOneCitationCoverMultipleBulletItems() {
        String answer = "- Lucene supports BM25 [" + CHUNK_ONE + "]\n- Qdrant stores vectors";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void doesNotLetACitationLineCoverTheNextLine() {
        String answer = "Lucene provides BM25.\n[" + CHUNK_ONE + "]\nQdrant stores vectors.";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void stillSplitsAfterAnAbbreviationThatEndsASentence() {
        String answer = "Install the package, etc. Then configure it [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void treatsPlainLinesStartingWithUppercaseAsSeparateUnits() {
        String answer = "Lucene supports BM25 [" + CHUNK_ONE + "]\nQdrant stores vectors";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void doesNotTreatLongImperativePhrasesAsHeadings() {
        String answer = "Use Lucene for BM25\nLucene provides BM25 [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void keepsATrailingCitationFromCoveringTheNextSentence() {
        String answer = "Qdrant stores vectors. [" + CHUNK_ONE + "] It supports HNSW.";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isFalse();
        assertThat(result.coverage()).isEqualTo(0.5);
    }

    @Test
    void mergesWrappedBulletContinuations() {
        String answer = "- Lucene provides BM25 ranking\n  across sparse retrieval [" + CHUNK_ONE + "]";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void mergesIndentedUppercaseBulletContinuations() {
        String answer = "- Lucene provides BM25 ranking\n  Qdrant integration [" + CHUNK_ONE + "]";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }

    @Test
    void ignoresBoldAndPlainTextHeadings() {
        String boldHeading = "**Summary**\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String plainHeading = "Summary\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String answerHeading = "Answer:\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String noteHeading = "Note:\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String useCasesHeading = "Use Cases\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String sentenceCaseHeading = "Key findings\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String howItWorksHeading = "How It Works\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String bestPracticesHeading = "Best Practices\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String prerequisitesHeading = "Prerequisites\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String takeawaysHeading = "Key Takeaways\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String faqHeading = "FAQ\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String hybridHeading = "How Hybrid Retrieval Works\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String usingHeading = "Using BM25 for Retrieval\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String fusionHeading = "Reciprocal Rank Fusion Overview\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String qdrantHeading = "Hybrid Retrieval with Qdrant\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String installHeading = "Install Qdrant\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String configureHeading = "Configure Qdrant\nLucene provides BM25 [" + CHUNK_ONE + "].";
        String setUpHeading = "Set Up\nLucene provides BM25 [" + CHUNK_ONE + "].";

        assertThat(validator.validate(boldHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(plainHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(answerHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(noteHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(useCasesHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(sentenceCaseHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(howItWorksHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(bestPracticesHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(prerequisitesHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(takeawaysHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(faqHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(hybridHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(usingHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(fusionHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(qdrantHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(installHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(configureHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
        assertThat(validator.validate(setUpHeading, Set.of(CHUNK_ONE), 1.0).valid()).isTrue();
    }

    @Test
    void splitsSentencesStartingWithAcronymsOrNumbers() {
        String acronym = "Lucene provides BM25 [" + CHUNK_ONE + "]. HNSW is the graph algorithm.";
        String number = "Lucene provides BM25 [" + CHUNK_ONE + "]. 2024 was a leap year.";

        assertThat(validator.validate(acronym, Set.of(CHUNK_ONE), 1.0).coverage()).isEqualTo(0.5);
        assertThat(validator.validate(number, Set.of(CHUNK_ONE), 1.0).coverage()).isEqualTo(0.5);
    }

    @Test
    void splitsAfterSentenceFinalAbbreviations() {
        String us = "The company is based in the U.S. It uses Lucene [" + CHUNK_ONE + "].";
        String am = "The job runs at 2 a.m. It uses Lucene [" + CHUNK_ONE + "].";
        String no = "The answer is No. It uses Lucene [" + CHUNK_ONE + "].";

        assertThat(validator.validate(us, Set.of(CHUNK_ONE), 1.0).coverage()).isEqualTo(0.5);
        assertThat(validator.validate(am, Set.of(CHUNK_ONE), 1.0).coverage()).isEqualTo(0.5);
        assertThat(validator.validate(no, Set.of(CHUNK_ONE), 1.0).coverage()).isEqualTo(0.5);
    }

    @Test
    void doesNotSplitBeforeAnAllCapsContinuation() {
        String answer = "The U.S. GDP uses Lucene [" + CHUNK_ONE + "].";

        CitationValidator.ValidationResult result =
                validator.validate(answer, Set.of(CHUNK_ONE), 1.0);

        assertThat(result.valid()).isTrue();
        assertThat(result.coverage()).isEqualTo(1.0);
    }
}