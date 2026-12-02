package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.infra.event.IngestionLandingCompletedEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcIntegrationCoordinatorAutoSyncTest {

    private final CatalogFeatureProperties features = new CatalogFeatureProperties();
    private final JdbcCatalogSyncService sync = mock(JdbcCatalogSyncService.class);
    private final InfraCatalogSyncRunRepository runs = mock(InfraCatalogSyncRunRepository.class);
    private final InfraDataSourceRepository sources = mock(InfraDataSourceRepository.class);
    private final InfraDataSource lake = new InfraDataSource();
    private final BlockingQueue<RunState> completedRuns = new LinkedBlockingQueue<>();
    private JdbcIntegrationCoordinator coordinator;

    @BeforeEach
    void setUp() {
        features.setAutoSyncEnabled(true);
        lake.setId(UUID.randomUUID());
        lake.setStatus("ACTIVE");
        lake.setType("POSTGRESQL");
        when(sources.findById(lake.getId())).thenReturn(Optional.of(lake));
        when(runs.save(any())).thenAnswer(call -> {
            InfraCatalogSyncRun run = call.getArgument(0);
            if (run.getId() == null) run.setId(UUID.randomUUID());
            if (run.getFinishedAt() != null) {
                completedRuns.add(new RunState(run.getStatus(), run.getError(), run.getReason()));
            }
            return run;
        });
        when(sync.synchronize(eq(lake), any())).thenReturn(result());
        coordinator = new JdbcIntegrationCoordinator(
            sync, features, mock(CatalogDatasetRepository.class), runs,
            new ObjectMapper().findAndRegisterModules(), sources
        );
    }

    @Test
    void manualAsyncCollectionKeepsTheRequestInitiatorInBothWorkers() throws Exception {
        features.setMultiSourceEnabled(true);
        CompletableFuture<String> jdbcInitiator = new CompletableFuture<>();
        when(sync.synchronizeAllActive(any())).thenAnswer(call -> {
            jdbcInitiator.complete(SecurityUtils.getCurrentUserLogin().orElse("system"));
            return List.of();
        });
        InceptorCatalogSyncService primary = mock(InceptorCatalogSyncService.class);
        CompletableFuture<String> primaryInitiator = new CompletableFuture<>();
        when(primary.synchronize(any())).thenAnswer(call -> {
            primaryInitiator.complete(SecurityUtils.getCurrentUserLogin().orElse("system"));
            return InceptorCatalogSyncService.CatalogSyncResult.inactive();
        });
        var primaryCoordinator = new InceptorIntegrationCoordinator(
            null, mock(CatalogDatasetRepository.class), primary, runs, new ObjectMapper().findAndRegisterModules()
        );

        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated("collector", null, List.of())
        );
        try {
            coordinator.synchronizeAsync("api:manual");
            primaryCoordinator.synchronizeAsync("api:manual");
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(jdbcInitiator.get(3, TimeUnit.SECONDS)).isEqualTo("collector");
        assertThat(primaryInitiator.get(3, TimeUnit.SECONDS)).isEqualTo("collector");
    }

    @Test
    void collectsOnlyTheLandingSourceEvenWhenMultiSourceSelectionIsDisabled() throws Exception {
        coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
        verify(sync, timeout(3000)).synchronize(eq(lake), any());
        verify(sync, never()).synchronizeAllActive(any());
        assertThat(completedRuns.poll(3, TimeUnit.SECONDS)).isEqualTo(new RunState("SUCCESS", null, "ingestion-completed"));
    }

    @Test
    void explicitDisableAndInvalidEventsDoNotCollect() {
        features.setAutoSyncEnabled(false);
        coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
        coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(null));
        verifyNoInteractions(sync, sources, runs);
    }

    @Test
    void anotherLandingDuringCollectionIsCollectedAfterTheRunningScan() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(sync.synchronize(eq(lake), any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(3, TimeUnit.SECONDS)).isTrue();
            return result();
        });
        try {
            coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 10; i++) {
                coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
            }
        } finally {
            release.countDown();
        }
        verify(sync, timeout(3000).times(2)).synchronize(eq(lake), any());
        assertThat(completedRuns.poll(3, TimeUnit.SECONDS)).isEqualTo(new RunState("SUCCESS", null, "ingestion-completed"));
        assertThat(completedRuns.poll(3, TimeUnit.SECONDS)).isEqualTo(new RunState("SUCCESS", null, "ingestion-completed"));
    }

    @Test
    void landingDuringScheduledBatchIsNotLost() throws Exception {
        features.setMultiSourceEnabled(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(sync.synchronizeAllActive(any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(3, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        CompletableFuture<?> batch = CompletableFuture.runAsync(() -> coordinator.synchronize("scheduled"));
        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
        } finally {
            release.countDown();
        }
        batch.get(3, TimeUnit.SECONDS);
        verify(sync, timeout(3000)).synchronize(eq(lake), any());
    }

    @Test
    void inactiveSourcesAreNotCollected() {
        lake.setStatus("INACTIVE");
        coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
        verify(sources, timeout(3000)).findById(lake.getId());
        verifyNoInteractions(sync);
    }

    @Test
    void collectionFailureIsRecordedWithoutFailingTheLandingCallback() throws Exception {
        when(sync.synchronize(eq(lake), any())).thenThrow(new IllegalStateException("test JDBC unavailable"));
        coordinator.onIngestionLandingCompleted(new IngestionLandingCompletedEvent(lake.getId()));
        assertThat(completedRuns.poll(3, TimeUnit.SECONDS)).isEqualTo(new RunState("FAILED", "test JDBC unavailable", "ingestion-completed"));
    }

    @Test
    void transactionCommitStartsCollectionAndRollbackDoesNot() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(JdbcIntegrationCoordinator.class, () -> coordinator);
            context.refresh();
            context.publishEvent(new IngestionLandingCompletedEvent(lake.getId()));
            verifyNoInteractions(sync);
            TransactionTemplate tx = new TransactionTemplate(new TestTransactionManager());
            tx.executeWithoutResult(status -> {
                context.publishEvent(new IngestionLandingCompletedEvent(lake.getId()));
                verifyNoInteractions(sync);
                status.setRollbackOnly();
            });
            verifyNoInteractions(sync);
            tx.executeWithoutResult(status -> {
                context.publishEvent(new IngestionLandingCompletedEvent(lake.getId()));
                verifyNoInteractions(sync);
            });
            verify(sync, timeout(3000)).synchronize(eq(lake), any());
        }
    }

    private JdbcCatalogSyncService.JdbcSyncResult result() {
        return new JdbcCatalogSyncService.JdbcSyncResult(
            lake.getId(), "SUCCESS", null, 1L, "PostgreSQL", "17", List.of("public"),
            1, 1, 0, 1, 3, 0, 0, 0
        );
    }

    private static class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }

    private record RunState(String status, String error, String reason) {}
}
