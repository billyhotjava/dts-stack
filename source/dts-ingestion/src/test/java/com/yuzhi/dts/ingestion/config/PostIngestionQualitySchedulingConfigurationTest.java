package com.yuzhi.dts.ingestion.config;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowRetryScheduler;
import com.yuzhi.dts.ingestion.service.PostIngestionQualityWorkflowService;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.*;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class PostIngestionQualitySchedulingConfigurationTest {
    static class Probe {
        final CountDownLatch qualityStarted = new CountDownLatch(1);
        final CountDownLatch releaseQuality = new CountDownLatch(1);
        final CountDownLatch runtimeObserved = new CountDownLatch(1);
        @Scheduled(fixedDelay = 10)
        void runtime() {
            if (qualityStarted.getCount() == 0 && releaseQuality.getCount() == 1) runtimeObserved.countDown();
        }
    }
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingFixture {}

    @Test
    void aBlockedActualQualityRetryJobCannotOccupyOrReplaceTheDefaultScheduler() {
        var executions = mock(IngestionExecutionRepository.class);
        var workflow = mock(PostIngestionQualityWorkflowService.class);
        var probe = new Probe();
        when(workflow.trigger(71L)).thenAnswer(call -> {
            probe.qualityStarted.countDown();
            probe.releaseQuality.await(10, TimeUnit.SECONDS);
            return null;
        });
        var execution = new IngestionExecution();
        execution.setId(71L);
        when(executions.findDueQualityWorkflowRetries(any(), any())).thenReturn(List.of(execution));
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class, TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingFixture.class, PostIngestionQualitySchedulingConfiguration.class,
                PostIngestionQualityWorkflowRetryScheduler.class)
            .withBean(IngestionExecutionRepository.class, () -> executions)
            .withBean(PostIngestionQualityWorkflowService.class, () -> workflow)
            .withBean(Probe.class, () -> probe)
            .withPropertyValues("spring.task.scheduling.pool.size=1", "spring.task.scheduling.thread-name-prefix=baseline-")
            .run(context -> {
                assertThat(context).hasNotFailed().hasBean("taskScheduler").hasBean("ingestionQualityScheduler");
                var baseline = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                var quality = context.getBean("ingestionQualityScheduler", ThreadPoolTaskScheduler.class);
                assertThat(baseline).isNotSameAs(quality);
                assertThat(baseline.getThreadNamePrefix()).isEqualTo("baseline-");
                assertThat(baseline.getPoolSize()).isEqualTo(1);
                assertThat(quality.getThreadNamePrefix()).isEqualTo("ingestion-quality-");
                assertThat(quality.getPoolSize()).isEqualTo(1);
                try {
                    assertThat(probe.qualityStarted.await(2, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.runtimeObserved.await(2, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.releaseQuality.getCount()).isEqualTo(1);
                } finally {
                    probe.releaseQuality.countDown();
                }
                verify(workflow).trigger(71L);
            });
    }
}
