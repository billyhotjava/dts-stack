package com.yuzhi.dts.ingestion.config;

import static org.assertj.core.api.Assertions.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.*;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class IngestionHistorySchedulingConfigurationTest {
    static class Probe {
        final CountDownLatch historyStarted = new CountDownLatch(1);
        final CountDownLatch releaseHistory = new CountDownLatch(1);
        final CountDownLatch runtimeObserved = new CountDownLatch(1);
        @Scheduled(scheduler = "ingestionHistoryScheduler", fixedDelay = 60000)
        void history() throws InterruptedException {
            historyStarted.countDown();
            releaseHistory.await(10, TimeUnit.SECONDS);
        }
        @Scheduled(fixedDelay = 10)
        void runtime() {
            if (historyStarted.getCount()==0 && releaseHistory.getCount()==1) runtimeObserved.countDown();
        }
    }
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingFixture {
        @Bean Probe probe() { return new Probe(); }
    }

    @Test void aBlockedHistoryJobDoesNotReplaceOrOccupyTheDefaultScheduler() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class, TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingFixture.class, IngestionHistorySchedulingConfiguration.class)
            .withPropertyValues("spring.task.scheduling.pool.size=1", "spring.task.scheduling.thread-name-prefix=baseline-")
            .run(context -> {
                assertThat(context).hasNotFailed().hasBean("taskScheduler").hasBean("ingestionHistoryScheduler");
                var baseline = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                var history = context.getBean("ingestionHistoryScheduler", ThreadPoolTaskScheduler.class);
                assertThat(baseline).isNotSameAs(history);
                assertThat(baseline.getPoolSize()).isEqualTo(1);
                assertThat(baseline.getThreadNamePrefix()).isEqualTo("baseline-");
                var probe = context.getBean(Probe.class);
                try {
                    assertThat(probe.historyStarted.await(2, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.runtimeObserved.await(2, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.releaseHistory.getCount()).isEqualTo(1);
                } finally {
                    probe.releaseHistory.countDown();
                }
            });
    }
}
