package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.HybridRagApplication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts the existing application as a non-web evaluation process.
 *
 * <p>The {@code evaluation} profile supplies {@code application-evaluation.yml}. The context is
 * always closed, including on the enabled path: when {@code rag.evaluation.enabled=true} an
 * {@link EvaluationRunner} bean (if present) runs before the context closes, then the JVM exits.
 */
public final class EvaluationApplication {

    private static final Logger LOGGER = LoggerFactory.getLogger(EvaluationApplication.class);

    private EvaluationApplication() {
    }

    public static void main(String[] args) throws Exception {
        run(builder().run(args));
    }

    static void run(ConfigurableApplicationContext context) throws Exception {
        try (context) {
            EvaluationProperties properties = context.getBean(EvaluationProperties.class);
            if (!properties.enabled()) {
                LOGGER.info("rag.evaluation.enabled=false; no evaluation executed");
                return;
            }
            EvaluationRunner runner = context.getBeanProvider(EvaluationRunner.class).getIfAvailable();
            if (runner == null) {
                LOGGER.info("rag.evaluation.enabled=true; no evaluation runner registered");
                return;
            }
            runner.run(properties);
        }
    }

    static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(HybridRagApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("evaluation");
    }
}