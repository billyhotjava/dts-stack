package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

class ModelImportLeaseConfigurationTest {
    @Test
    void importHeartbeatsUseTheirOwnThreadsWithoutReplacingTheApplicationScheduler() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(ProbeConfiguration.class, ModelImportLeaseConfiguration.class)
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class)).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean("taskScheduler")).isNotSameAs(context.getBean(ModelImportLeaseConfiguration.SCHEDULER));
                Probe probe = context.getBean(Probe.class);
                assertThat(probe.started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(probe.leaseThread.get()).startsWith("model-import-lease-");
                assertThat(probe.applicationThread.get()).doesNotStartWith("model-import-lease-");
            });
    }

    @Configuration
    @EnableScheduling
    static class ProbeConfiguration {
        @Bean Probe probe() { return new Probe(); }
    }

    static class Probe {
        final CountDownLatch started = new CountDownLatch(2);
        final AtomicReference<String> leaseThread = new AtomicReference<>();
        final AtomicReference<String> applicationThread = new AtomicReference<>();
        @Scheduled(fixedDelay = 60_000, scheduler = ModelImportLeaseConfiguration.SCHEDULER)
        public void heartbeat() { leaseThread.set(Thread.currentThread().getName()); started.countDown(); }
        @Scheduled(fixedDelay = 60_000)
        public void applicationJob() { applicationThread.set(Thread.currentThread().getName()); started.countDown(); }
    }
}
