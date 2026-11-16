package com.yuzhi.dts.dataservice.config;

import com.yuzhi.dts.dataservice.access.CallCounter;
import com.yuzhi.dts.dataservice.audit.AuditForwarder;
import com.yuzhi.dts.dataservice.mdm.MdmSnapshotSyncService;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Background jobs, each on its own fixed delay from configuration. Disabled in tests with
 * {@code dts.dataservice.scheduling.enabled=false}.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "dts.dataservice.scheduling", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(SchedulingConfiguration.class);

    private final DataserviceProperties properties;
    private final MdmSnapshotSyncService syncService;
    private final AuditForwarder auditForwarder;
    private final CallCounter callCounter;
    private final Clock clock;

    public SchedulingConfiguration(
        DataserviceProperties properties,
        MdmSnapshotSyncService syncService,
        AuditForwarder auditForwarder,
        CallCounter callCounter,
        Clock clock
    ) {
        this.properties = properties;
        this.syncService = syncService;
        this.auditForwarder = auditForwarder;
        this.callCounter = callCounter;
        this.clock = clock;
    }

    @Bean
    TaskScheduler dataserviceTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("dataservice-job-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(dataserviceTaskScheduler());
        if (properties.getMdm().isSyncEnabled()) {
            registrar.addFixedDelayTask(
                new org.springframework.scheduling.config.FixedDelayTask(
                    guarded("mdm_sync", syncService::syncAll),
                    properties.getMdm().getSyncInterval(),
                    properties.getMdm().getInitialDelay()
                )
            );
        }
        registrar.addFixedDelayTask(
            new org.springframework.scheduling.config.FixedDelayTask(
                guarded("audit_forward", auditForwarder::forwardDue),
                properties.getAudit().getPollInterval(),
                properties.getAudit().getPollInterval()
            )
        );
        registrar.addFixedDelayTask(
            new org.springframework.scheduling.config.FixedDelayTask(
                guarded("call_counter_flush", callCounter::flush),
                properties.getOpenapi().getCounterFlushInterval(),
                properties.getOpenapi().getCounterFlushInterval()
            )
        );
        log.info(
            "event=scheduling_configured mdmSyncEnabled={} mdmSyncInterval={} at={}",
            properties.getMdm().isSyncEnabled(),
            properties.getMdm().getSyncInterval(),
            clock.instant()
        );
    }

    private static Runnable guarded(String name, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException ex) {
                log.error("event=scheduled_job_failed job={} cause={}", name, ex.getClass().getSimpleName(), ex);
            }
        };
    }
}
