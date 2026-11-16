package com.yuzhi.dts.ingestion.service;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the execution's sealed plan before the worker leaves the metadata transaction. */
@Service
public class IngestionLineageExecutionLoader {
    private final IngestionExecutionRepository executions;
    private final IngestionAccessContractService contracts;

    public IngestionLineageExecutionLoader(IngestionExecutionRepository executions, IngestionAccessContractService contracts) {
        this.executions = executions;
        this.contracts = contracts;
    }

    @Transactional(readOnly = true)
    public Work load(long executionId) {
        var execution = executions.findById(executionId)
            .orElseThrow(() -> new IllegalStateException("原接入执行不存在"));
        if (!"success".equalsIgnoreCase(execution.getStatus())) {
            throw new IllegalStateException("接入数据尚未确认成功");
        }
        if (execution.getTaskRevisionId() == null) {
            throw new IllegalStateException("原执行缺少已封存的接入配置修订");
        }
        var task = contracts.materializeExecutionTask(execution.getTask(), execution.getTaskRevisionId());
        return new Work(task, execution);
    }

    public record Work(IngestionTask task, IngestionExecution execution) {}
}
