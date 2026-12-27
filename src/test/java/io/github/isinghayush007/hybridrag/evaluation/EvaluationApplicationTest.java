package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class EvaluationApplicationTest {

    @Test
    void enabledRunInvokesRunnerThenClosesContext() throws Exception {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        AtomicReference<EvaluationProperties> seen = new AtomicReference<>();
        context.registerBean(EvaluationProperties.class, () -> properties(true));
        context.registerBean(EvaluationRunner.class, () -> seen::set);
        context.refresh();

        EvaluationApplication.run(context);

        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().enabled()).isTrue();
        assertThat(context.isActive()).isFalse();
    }

    @Test
    void disabledRunClosesWithoutInvokingRunner() throws Exception {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        AtomicBoolean invoked = new AtomicBoolean();
        context.registerBean(EvaluationProperties.class, () -> properties(false));
        context.registerBean(EvaluationRunner.class, () -> properties -> invoked.set(true));
        context.refresh();

        EvaluationApplication.run(context);

        assertThat(invoked).isFalse();
        assertThat(context.isActive()).isFalse();
    }

    @Test
    void enabledRunClosesContextWhenRunnerFails() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(EvaluationProperties.class, () -> properties(true));
        context.registerBean(EvaluationRunner.class, () -> properties -> {
            throw new IllegalStateException("evaluation failed");
        });
        context.refresh();

        assertThatThrownBy(() -> EvaluationApplication.run(context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("evaluation failed");
        assertThat(context.isActive()).isFalse();
    }

    private static EvaluationProperties properties(boolean enabled) {
        return new EvaluationProperties(
                enabled,
                "./corpus",
                "./golden.jsonl",
                "./output",
                1,
                20,
                10,
                "./baseline-lucene",
                "baseline-collection",
                false,
                false);
    }
}