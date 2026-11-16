package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IngestionLineageExecutionLoaderTest {
    private final IngestionExecutionRepository executions = mock(IngestionExecutionRepository.class);
    private final IngestionAccessContractService contracts = mock(IngestionAccessContractService.class);
    private final IngestionLineageExecutionLoader loader = new IngestionLineageExecutionLoader(executions, contracts);

    @Test void usesTheExecutionRevisionInsteadOfTheCurrentEditableTaskPlan() {
        var current = new IngestionTask();
        current.setId(7L);
        current.setName("newly edited task");
        var sealed = new IngestionTask();
        sealed.setId(7L);
        sealed.setName("original execution task");
        var execution = new IngestionExecution();
        execution.setId(41L);
        execution.setTask(current);
        execution.setStatus("success");
        execution.setTaskRevisionId(17L);
        when(executions.findById(41L)).thenReturn(Optional.of(execution));
        when(contracts.materializeExecutionTask(current, 17L)).thenReturn(sealed);
        var work = loader.load(41L);
        assertThat(work.task()).isSameAs(sealed);
        assertThat(work.execution()).isSameAs(execution);
    }

    @Test void missingOriginalRevisionCannotFallBackToCurrentConfiguration() {
        var execution = new IngestionExecution();
        execution.setStatus("success");
        when(executions.findById(41L)).thenReturn(Optional.of(execution));
        assertThatThrownBy(() -> loader.load(41L)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("修订");
        verifyNoInteractions(contracts);
    }

    @Test void uncommittedDataCannotProduceASuccessNotification() {
        var execution = new IngestionExecution();
        execution.setStatus("running");
        execution.setTaskRevisionId(17L);
        when(executions.findById(41L)).thenReturn(Optional.of(execution));
        assertThatThrownBy(() -> loader.load(41L)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("尚未确认成功");
        verifyNoInteractions(contracts);
    }
}
