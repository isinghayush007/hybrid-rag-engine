package io.github.isinghayush007.hybridrag.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class GroundedAnswerPropertiesTest {

    @Test
    void acceptsThresholdsAtTheBoundaries() {
        GroundedAnswerProperties properties = new GroundedAnswerProperties(0.0, 1.0);

        assertThat(properties.evidenceThreshold()).isZero();
        assertThat(properties.citationCoverageThreshold()).isEqualTo(1.0);
    }

    @Test
    void rejectsThresholdsOutsideTheUnitInterval() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new GroundedAnswerProperties(-0.1, 1.0))
                .withMessageContaining("Evidence");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new GroundedAnswerProperties(0.0, 1.1))
                .withMessageContaining("coverage");
    }
}