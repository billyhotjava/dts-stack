package com.yuzhi.dts.platform.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.task.DelegatingSecurityContextAsyncTaskExecutor;

/**
 * Background workers for dbt package import apply (S106 F4-T02).
 *
 * <p>The request thread validates, preflights and registers the apply attempt; candidates then run on this
 * pool so a large package does not depend on one HTTP request's lifetime. Progress is read from the attempt,
 * and a crashed worker is recovered by the existing lease expiry, which marks unfinished candidates as
 * retryable failures. Saturation falls back to running on the caller thread instead of dropping work.
 */
@Configuration
@ConditionalOnProperty(prefix = "dts.modeling.import", name = "async-apply", havingValue = "true", matchIfMissing = true)
public class ModelImportExecutorConfiguration {

    public static final String APPLY_EXECUTOR = "modelImportApplyExecutor";

    @Bean(name = APPLY_EXECUTOR)
    public AsyncTaskExecutor modelImportApplyExecutor(
        @Value("${dts.modeling.import.apply-workers:2}") int workers,
        @Value("${dts.modeling.import.apply-queue-capacity:20}") int queueCapacity
    ) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int poolSize = Math.max(1, Math.min(workers, 8));
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(Math.max(0, queueCapacity));
        executor.setThreadNamePrefix("model-import-apply-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        // Candidate creation audits and authorisation checks must see the user who started the apply.
        return new DelegatingSecurityContextAsyncTaskExecutor(executor);
    }
}
