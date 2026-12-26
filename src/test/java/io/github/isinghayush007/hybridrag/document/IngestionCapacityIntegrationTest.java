package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IngestionCapacityIntegrationTest extends PostgresIntegrationTestBase {

    @Autowired
    private DocumentIngestionService ingestionService;

    @Autowired
    private ThreadPoolTaskExecutor ingestionExecutor;

    @Test
    void rejectsWorkWhenExecutorIsStopped() {
        ingestionExecutor.shutdown();

        assertThat(ingestionService.ingestAsync("version")).isFalse();
    }
}