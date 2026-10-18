package com.yuzhi.dts.platform.config;

import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewJobService;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.task.DelegatingSecurityContextAsyncTaskExecutor;

/**
 * Background workers for model import preview jobs (S106 F4-T02).
 *
 * <p>Unlike apply, a saturated pool rejects the job instead of running it on the request thread: a large preview on
 * the request thread is exactly what would hit the proxy timeout, so the operator is told to retry shortly.
 */
@Configuration
public class ModelImportPreviewExecutorConfiguration {

    @Bean(name = ModelSpecImportPreviewJobService.PREVIEW_EXECUTOR)
    public AsyncTaskExecutor modelImportPreviewExecutor(
        @Value("${dts.modeling.import.preview-workers:2}") int workers,
        @Value("${dts.modeling.import.preview-queue-capacity:10}") int queueCapacity
    ) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int poolSize = Math.max(1, Math.min(workers, 8));
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(Math.max(0, queueCapacity));
        executor.setThreadNamePrefix("model-import-preview-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return new DelegatingSecurityContextAsyncTaskExecutor(executor);
    }
}
