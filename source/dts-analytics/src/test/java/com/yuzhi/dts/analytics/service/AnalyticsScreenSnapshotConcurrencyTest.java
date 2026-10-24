package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(properties = { "spring.liquibase.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop" }, showSql = false)
@ContextConfiguration(classes = AnalyticsScreenSnapshotConcurrencyTest.Persistence.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AnalyticsScreenSnapshotConcurrencyTest {

    @Configuration
    @EntityScan(basePackageClasses = AnalyticsScreen.class)
    @EnableJpaRepositories(basePackageClasses = AnalyticsScreenRepository.class)
    static class Persistence {}

    @Autowired
    private AnalyticsScreenRepository screens;
    private AnalyticsClassificationClient client;
    private AnalyticsConsumerClassificationService service;

    @BeforeEach
    void setUp() {
        client = mock(AnalyticsClassificationClient.class);
        service = new AnalyticsConsumerClassificationService(client, mock(AnalyticsCardRepository.class),
            mock(AnalyticsDashboardCardRepository.class), mock(AnalyticsMetricRepository.class), screens,
            mock(AnalyticsTableRepository.class), mock(AnalyticsDatabaseRepository.class),
            mock(AnalyticsSemanticModelRepository.class), new ObjectMapper());
    }

    @Test
    void concurrentEditIsKeptAndOldBackgroundResultIsRejected() {
        AnalyticsScreen detached = screen();
        when(client.derive(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            AnalyticsScreen edited = screens.findById(detached.getId()).orElseThrow();
            edited.setName("customer edit");
            edited.setPagesJson("[{\"id\":\"new-page\"}]");
            screens.saveAndFlush(edited);
            return result(detached);
        });

        assertThatThrownBy(() -> service.deriveLegacyScreen(detached))
            .isInstanceOf(OptimisticLockingFailureException.class);
        AnalyticsScreen current = screens.findById(detached.getId()).orElseThrow();
        assertThat(current.getName()).isEqualTo("customer edit");
        assertThat(current.getPagesJson()).isEqualTo("[{\"id\":\"new-page\"}]");
        assertThat(current.getClassificationSnapshotId()).isNull();
    }

    @Test
    void backgroundUpdateOnlyChangesClassificationAndPreservesTheScreen() {
        AnalyticsScreen detached = screen();
        var updatedAt = detached.getUpdatedAt();
        when(client.derive(any(), any(), any(), any(), any())).thenReturn(result(detached));
        service.deriveLegacyScreen(detached);
        AnalyticsScreen current = screens.findById(detached.getId()).orElseThrow();
        // A derived classification is not an edit: the modification time stays, editors see no conflict.
        assertThat(current.getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(current.getName()).isEqualTo("original");
        assertThat(current.getPagesJson()).isEqualTo("[]");
        assertThat(current.getClassificationSnapshotId()).isEqualTo("snapshot");
        assertThat(current.getManualClassificationFloor()).isEqualTo("SECRET");
    }

    private AnalyticsScreen screen() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setName("original");
        screen.setClassification("SECRET");
        screen.setManualClassificationFloor("SECRET");
        screen.setComponentsJson("[]");
        screen.setPagesJson("[]");
        screens.saveAndFlush(screen);
        return screens.findById(screen.getId()).orElseThrow();
    }

    private AnalyticsClassificationClient.ClassificationResult result(AnalyticsScreen screen) {
        return new AnalyticsClassificationClient.ClassificationResult("SCREEN", "screen:" + screen.getId(),
            "SECRET", "snapshot", 1L, List.of(), "SECRET", List.of());
    }
}
