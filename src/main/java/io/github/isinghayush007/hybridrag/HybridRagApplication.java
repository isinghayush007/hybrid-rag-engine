package io.github.isinghayush007.hybridrag;

import io.github.isinghayush007.hybridrag.config.RagProperties;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

@SpringBootApplication
@ConfigurationPropertiesScan
public class HybridRagApplication {

    public static void main(String[] args) {
        SpringApplication.run(HybridRagApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    TransactionalOperator transactionalOperator(ReactiveTransactionManager transactionManager) {
        return TransactionalOperator.create(transactionManager);
    }

    @Bean(destroyMethod = "dispose")
    Scheduler contentLockScheduler() {
        return Schedulers.newBoundedElastic(64, 10_000, "content-lock");
    }

    @Bean(destroyMethod = "shutdown")
    ThreadPoolTaskExecutor ingestionExecutor(RagProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.ingestion().maxInFlight());
        executor.setMaxPoolSize(properties.ingestion().maxInFlight());
        executor.setQueueCapacity(properties.ingestion().queueCapacity());
        executor.setThreadNamePrefix("ingestion-");
        return executor;
    }
}
