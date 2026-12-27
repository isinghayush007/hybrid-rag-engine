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
 * <p>The {@code evaluation} profile supplies {@code application-evaluation.yml}. Unless
 * {@code rag.evaluation.enabled=true}, the context is closed immediately and no evaluation runs.
 */
public final class EvaluationApplication {

    private static final Logger LOGGER = LoggerFactory.getLogger(EvaluationApplication.class);

    private EvaluationApplication() {
    }

    public static void main(String[] args) {
        ConfigurableApplicationContext context = builder().run(args);
        EvaluationProperties properties = context.getBean(EvaluationProperties.class);
        if (!properties.enabled()) {
            LOGGER.info("rag.evaluation.enabled=false; no evaluation executed");
            context.close();
        }
    }

    static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(HybridRagApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("evaluation");
    }
}