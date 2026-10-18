package com.yuzhi.dts.platform.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Lease heartbeats must not wait behind unrelated scheduled jobs or the import worker queue. */
@Configuration
public class ModelImportLeaseConfiguration {
    public static final String SCHEDULER = "modelImportLeaseScheduler";

    @Bean(name = SCHEDULER, defaultCandidate = false)
    public ThreadPoolTaskScheduler modelImportLeaseScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("model-import-lease-");
        scheduler.setDaemon(true);
        return scheduler;
    }
}
