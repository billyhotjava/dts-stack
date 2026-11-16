package com.yuzhi.dts.ingestion.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Separate slow runtime/DDL/network work from cancellation and coordination timers. */
@Configuration(proxyBeanMethods = false)
public class IngestionRuntimeSchedulingConfiguration {
    @Bean(name = "ingestionRuntimeScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler runtimeScheduler() { return scheduler("ingestion-runtime-"); }

    @Bean(name = "ingestionControlScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler controlScheduler() { return scheduler("ingestion-control-"); }

    @Bean(name = "ingestionMaintenanceScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler maintenanceScheduler() { return scheduler("ingestion-maintenance-"); }

    @Bean(name = "ingestionRollbackDispatchScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler rollbackDispatchScheduler() { return scheduler("ingestion-rollback-dispatch-"); }

    @Bean(name = "ingestionApiRecoveryScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler apiRecoveryScheduler() { return scheduler("ingestion-api-recovery-"); }

    @Bean(name = "ingestionAdmissionScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler admissionScheduler() { return scheduler("ingestion-admission-"); }

    @Bean(name = "ingestionArtifactScheduler", defaultCandidate = false)
    public ThreadPoolTaskScheduler artifactScheduler() { return scheduler("ingestion-artifact-"); }

    private ThreadPoolTaskScheduler scheduler(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setAwaitTerminationSeconds(5);
        return scheduler;
    }
}
