package com.yuzhi.dts.ingestion.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Quality service latency must not occupy ingestion runtime or cancellation polling. */
@Configuration(proxyBeanMethods = false)
public class PostIngestionQualitySchedulingConfiguration {
    @Bean(name = "ingestionQualityScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler ingestionQualityScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ingestion-quality-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setAwaitTerminationSeconds(5);
        return scheduler;
    }
}
