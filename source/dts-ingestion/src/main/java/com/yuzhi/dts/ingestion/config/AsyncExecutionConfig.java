package com.yuzhi.dts.ingestion.config;

import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class AsyncExecutionConfig {
    @Value("${dts.ingestion.executor.core-pool-size:2}")
    private int corePoolSize = 2;
    @Value("${dts.ingestion.executor.max-pool-size:8}")
    private int maxPoolSize = 8;
    @Value("${dts.ingestion.executor.queue-capacity:200}")
    private int queueCapacity = 200;

    @Bean(name = "ingestionTaskExecutor")
    public Executor ingestionTaskExecutor() {
        if (corePoolSize < 1 || maxPoolSize < corePoolSize || maxPoolSize > 1024
            || queueCapacity < 0 || queueCapacity > 10000) throw new IllegalArgumentException("INGESTION_EXECUTOR_BUDGET_INVALID");
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("ingestion-task-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
