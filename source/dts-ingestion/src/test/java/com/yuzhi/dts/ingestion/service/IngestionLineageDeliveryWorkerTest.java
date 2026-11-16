package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class IngestionLineageDeliveryWorkerTest {
    private final IngestionLineageDeliveryStore store = mock(IngestionLineageDeliveryStore.class);
    private final IngestionLineageExecutionLoader loader = mock(IngestionLineageExecutionLoader.class);
    private final PlatformInfraClient platform = mock(PlatformInfraClient.class);
    private final IngestionLineageDeliveryWorker worker = new IngestionLineageDeliveryWorker(store, loader, platform);
    private final IngestionTask task = new IngestionTask();
    private final IngestionExecution execution = new IngestionExecution();
    private final IngestionLineageDeliveryStore.Attempt attempt = new IngestionLineageDeliveryStore.Attempt(41L, 1);

    @BeforeEach void fixture() {
        task.setId(7L);
        task.setSourceType("httpreader");
        execution.setId(41L);
        execution.setExecutionId("original-api-run");
        execution.setBatchId("original-batch");
        when(store.claim(41L)).thenReturn(attempt);
        when(loader.load(41L)).thenReturn(new IngestionLineageExecutionLoader.Work(task, execution));
        when(platform.syncIngestionExecutionLineage(task, execution)).thenReturn(true);
        when(platform.emitIngestionOpenLineageEvent(task, execution)).thenReturn(true);
    }

    @Test void confirmedApiPhasesCompleteTheOriginalClaim() {
        worker.deliver(41L);
        var order = inOrder(store, loader, platform);
        order.verify(store).claim(41L);
        order.verify(loader).load(41L);
        order.verify(platform).syncIngestionExecutionLineage(task, execution);
        order.verify(platform).emitIngestionOpenLineageEvent(task, execution);
        order.verify(store).complete(attempt);
    }

    @Test void unavailableClaimDoesNotReadOrNotify() {
        when(store.claim(41L)).thenReturn(null);
        worker.deliver(41L);
        verifyNoInteractions(loader, platform);
    }

    @Test void catalogTimeoutStopsBeforeNativeAndPersistsTheFailure() {
        var failure = new ResourceAccessException("timeout");
        when(platform.syncIngestionExecutionLineage(task, execution)).thenThrow(failure);
        worker.deliver(41L);
        verify(store).fail(attempt, failure);
        verify(platform, never()).emitIngestionOpenLineageEvent(any(), any());
        verify(store, never()).complete(any());
    }

    @Test void aNativeTimeoutReplaysBothPhasesWithTheSameOriginalExecution() {
        var failure = new ResourceAccessException("lost native acknowledgement");
        when(platform.emitIngestionOpenLineageEvent(task, execution)).thenThrow(failure).thenReturn(true);
        var next = new IngestionLineageDeliveryStore.Attempt(41L, 2);
        when(store.claim(41L)).thenReturn(attempt, next);
        worker.deliver(41L);
        worker.deliver(41L);
        verify(store).fail(attempt, failure);
        verify(platform, times(2)).syncIngestionExecutionLineage(task, execution);
        verify(platform, times(2)).emitIngestionOpenLineageEvent(task, execution);
        verify(store).complete(next);
    }

    @Test void localReceiptCommitFailurePropagatesAndLeavesTheRemoteOutcomeAlone() {
        var failure = new IllegalStateException("receipt commit failed");
        when(store.complete(attempt)).thenThrow(failure);
        assertThatThrownBy(() -> worker.deliver(41L)).isSameAs(failure);
        verify(store, never()).fail(any(), any());
    }

    @Test void nonApiSourcesKeepTheirExistingCatalogOnlyHandoff() {
        task.setSourceType("postgresql");
        worker.deliver(41L);
        verify(platform, never()).emitIngestionOpenLineageEvent(any(), any());
        verify(store).complete(attempt);
    }

    @Test void missingOriginalPlanBecomesAnIndependentDeliveryFailure() {
        var failure = new IllegalStateException("original sealed revision missing");
        when(loader.load(41L)).thenThrow(failure);
        worker.deliver(41L);
        verify(store).fail(attempt, failure);
        verifyNoInteractions(platform);
    }

    @Test void anUnconfirmedCatalogResponseIsNeverMarkedDelivered() {
        when(platform.syncIngestionExecutionLineage(task, execution)).thenReturn(false);
        worker.deliver(41L);
        verify(store).fail(eq(attempt), isA(IllegalStateException.class));
        verify(store, never()).complete(any());
        verify(platform, never()).emitIngestionOpenLineageEvent(any(), any());
    }
}
