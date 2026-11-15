package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

class IngestionCancellationObserverTest {
    IngestionExecution execution(long id) {
        var task = new IngestionTask(); task.setId(10L);
        var execution = new IngestionExecution(); execution.setId(id); execution.setTask(task);
        return execution;
    }

    @Test
    void unresolvedOldRunAndFailedCommitCannotStarveLaterRecords() {
        var executions = mock(IngestionExecutionRepository.class);
        var commands = mock(IngestionExecutionCommandService.class);
        when(executions.findMaxCancelRequestedExecutionId()).thenReturn(3L);
        when(executions.findCancellationPollBatch(0, 3, PageRequest.of(0, 50)))
            .thenReturn(List.of(execution(1), execution(2)));
        when(executions.findCancellationPollBatch(2, 3, PageRequest.of(0, 50)))
            .thenReturn(List.of(execution(3)));
        when(commands.reconcileCancellation(10L, 1L)).thenThrow(new IllegalStateException("commit failed"));
        var observer = new IngestionCancellationObserver(executions, commands);
        observer.observe();
        observer.observe();
        verify(commands).reconcileCancellation(10L, 2L);
        verify(commands).reconcileCancellation(10L, 3L);
    }

    @Test
    void eachSweepFreezesItsUpperBoundBeforeNewArrivals() {
        var executions = mock(IngestionExecutionRepository.class);
        var commands = mock(IngestionExecutionCommandService.class);
        when(executions.findMaxCancelRequestedExecutionId()).thenReturn(2L, 3L);
        when(executions.findCancellationPollBatch(0, 2, PageRequest.of(0, 50)))
            .thenReturn(List.of(execution(2)));
        when(executions.findCancellationPollBatch(0, 3, PageRequest.of(0, 50)))
            .thenReturn(List.of(execution(3)));
        var observer = new IngestionCancellationObserver(executions, commands);
        observer.observe();
        observer.observe();
        verify(commands).reconcileCancellation(10L, 2L);
        verify(commands).reconcileCancellation(10L, 3L);
        verify(executions, times(2)).findMaxCancelRequestedExecutionId();
    }

    @Test
    void emptyBatchFinishesSweepAndDoesNotInvokeCommands() {
        var executions = mock(IngestionExecutionRepository.class);
        var commands = mock(IngestionExecutionCommandService.class);
        when(executions.findMaxCancelRequestedExecutionId()).thenReturn(2L);
        when(executions.findCancellationPollBatch(anyLong(), anyLong(), any())).thenReturn(List.of());
        var observer = new IngestionCancellationObserver(executions, commands);
        observer.observe();
        observer.observe();
        verify(executions, times(2)).findMaxCancelRequestedExecutionId();
        verifyNoInteractions(commands);
    }
}
