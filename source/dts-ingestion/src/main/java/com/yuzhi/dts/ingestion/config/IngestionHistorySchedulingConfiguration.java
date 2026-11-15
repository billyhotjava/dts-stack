package com.yuzhi.dts.ingestion.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** History HTTP reads cannot occupy the existing runtime/cancellation scheduler. */
@Configuration(proxyBeanMethods = false)
public class IngestionHistorySchedulingConfiguration {
    @Bean(name = "ingestionHistoryScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler ingestionHistoryScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ingestion-history-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setAwaitTerminationSeconds(5);
        return scheduler;
    }
}
