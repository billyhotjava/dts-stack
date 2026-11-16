package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionHistorySync;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionHistorySyncRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.dto.IngestionHistorySyncDTO;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Background-only discovery. HTTP observation never runs in a metadata transaction. */
@Service
public class IngestionHistorySyncService {
    private static final Logger LOG = LoggerFactory.getLogger(IngestionHistorySyncService.class);
    private static final int SOURCE_BATCH = 10;
    private static final int RUN_PAGE = 20;
    private final IngestionTaskRepository tasks;
    private final IngestionTaskRevisionRepository revisions;
    private final IngestionExecutionRepository executions;
    private final IngestionHistorySyncRepository history;
    private final IngestionAccessContractService contracts;
    private final AirflowClient airflow;
    private final AtomicModelRefreshService atomic;
    private final TransactionTemplate transactions;
    @Value("${dts.airflow.history-sync-enabled:true}")
    private boolean enabled = true;
    private long legacyAfter, legacyThrough, revisionAfter, revisionThrough;

    public IngestionHistorySyncService(IngestionTaskRepository tasks, IngestionTaskRevisionRepository revisions,
        IngestionExecutionRepository executions, IngestionHistorySyncRepository history,
        IngestionAccessContractService contracts, AirflowClient airflow, AtomicModelRefreshService atomic,
        PlatformTransactionManager transactionManager) {
        this.tasks=tasks; this.revisions=revisions; this.executions=executions; this.history=history;
        this.contracts=contracts; this.airflow=airflow; this.atomic=atomic;
        transactions=new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(scheduler = "ingestionHistoryScheduler", fixedDelayString = "${dts.airflow.history-poll-interval-ms:30000}")
    public void poll() {
        if (!enabled) return;
        String legacy = IngestionAccessContractService.REVISION_LEGACY_UNSEALED;
        if (legacyAfter >= legacyThrough) {
            legacyAfter=0;
            legacyThrough=tasks.findMaxLegacyHistoryTaskId(legacy);
        }
        var legacyBatch=tasks.findLegacyHistoryBatch(legacyAfter,legacyThrough,legacy,PageRequest.of(0,SOURCE_BATCH));
        if (legacyBatch.isEmpty()) legacyAfter=legacyThrough;
        for (IngestionTask task : legacyBatch) {
            legacyAfter=task.getId();
            syncDag(task,null);
        }
        if (revisionAfter >= revisionThrough) {
            revisionAfter=0;
            revisionThrough=revisions.findMaxHistoryRevisionId(legacy);
        }
        var revisionBatch=revisions.findHistoryBatch(revisionAfter,revisionThrough,legacy,PageRequest.of(0,SOURCE_BATCH));
        if (revisionBatch.isEmpty()) revisionAfter=revisionThrough;
        for (IngestionTaskRevision revision : revisionBatch) {
            revisionAfter=revision.getId();
            syncDag(revision.getTask(),revision);
        }
    }

    private void syncDag(IngestionTask canonical, IngestionTaskRevision revision) {
        String sourceKey=revision==null ? "legacy:"+canonical.getAirflowDagId() : "revision:"+revision.getId();
        String dagId=revision==null ? canonical.getAirflowDagId() : null;
        try {
            IngestionTask runtime=revision==null ? canonical : contracts.materializeExecutionTask(canonical,revision.getId());
            dagId=runtime.getAirflowDagId();
            if (!StringUtils.hasText(dagId)) return; // This revision has no external DAG.
            if (Boolean.FALSE.equals(runtime.getAirflowEnabled())) {
                recordUnavailable(canonical.getId(),sourceKey,dagId,"SOURCE_DISABLED");
                return;
            }
            var previous=history.findByTaskIdAndSourceKey(canonical.getId(),sourceKey).orElse(null);
            int offset=previous==null ? 0 : previous.getNextOffset();
            Instant through=previous==null || previous.getScanThrough()==null ? Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS) : previous.getScanThrough();
            var observed=airflow.listDagRunsForHistory(dagId,offset,RUN_PAGE,through);
            final String observedDag=dagId;
            if (observed.isEmpty()) {
                recordUnavailable(canonical.getId(),sourceKey,observedDag,"NOT_CONFIGURED");
                return;
            }
            transactions.executeWithoutResult(tx -> importPage(canonical.getId(),sourceKey,runtime,revision,observedDag,
                previous,offset,through,observed.orElseThrow()));
        } catch (RuntimeException failure) {
            // One source's failure is durable and does not prevent the next source from being checked.
            LOG.warn("event=ingestion_history_sync_failed task={} revision={} error_type={} cause_type={}",
                canonical.getId(),revision==null ? null : revision.getId(),failure.getClass().getSimpleName(),
                failure.getCause()==null ? null : failure.getCause().getClass().getSimpleName());
            recordUnavailable(canonical.getId(),sourceKey,null,"FAILED");
        }
    }

    private void importPage(Long taskId, String sourceKey, IngestionTask runtime, IngestionTaskRevision revision, String dagId,
        IngestionHistorySync previous, int offset, Instant through, AirflowClient.DagRunHistoryPage page) {
        IngestionTask current=tasks.findByIdForUpdate(taskId).orElse(null);
        if (current==null) return; // Deletion won the race; no observation row is created.
        var latest=history.findByTaskIdAndSourceKey(taskId,sourceKey).orElse(null);
        int expectedOffset=previous==null ? 0 : previous.getNextOffset();
        Instant expectedThrough=previous==null ? null : previous.getScanThrough();
        if ((latest==null ? 0 : latest.getNextOffset())!=expectedOffset
            || !Objects.equals(latest==null ? null : latest.getScanThrough(),expectedThrough)) return;
        var existingRuns=new HashSet<String>();
        if (!page.runs().isEmpty()) existingRuns.addAll(executions.findHistoryRunIds(taskId,dagId,
            page.runs().stream().map(run -> (String)run.get("dag_run_id")).toList()));
        boolean requiresRuntimeBinding=false;
        boolean submissionOnly = (revision != null && Integer.valueOf(1).equals(revision.getRuntimeDispatchVersion()))
            || com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(runtime.getSourceType());
        for (Map<String,Object> run : page.runs()) {
            String runId=(String)run.get("dag_run_id");
            if (existingRuns.contains(runId)) continue;
            if (submissionOnly) continue; // Orchestration completion is not an independent data execution/commit.
            if (atomic.requiresCommitRecovery(runtime)) {
                // A newly invented execution id cannot prove a historical model commit marker.
                requiresRuntimeBinding=true;
                LOG.warn("event=ingestion_history_runtime_binding_required task={} dag={} run={}",taskId,dagId,runId);
                continue;
            }
            IngestionExecution execution=new IngestionExecution();
            execution.setTask(current);
            execution.setExecutionId(runId);
            execution.setAirflowDagId(dagId);
            execution.setTriggerMode("SCHEDULED");
            execution.setBatchId(UUID.randomUUID().toString());
            String nativeState=Objects.toString(run.get("state"),"").toLowerCase(Locale.ROOT);
            String status="success".equals(nativeState) ? "success"
                : ("failed".equals(nativeState) || "error".equals(nativeState) ? "failed" : "running");
            execution.setStatus(status);
            Instant started=parseInstant(run.get("start_date"));
            if (started==null) started=parseInstant(run.get("execution_date"));
            if (started==null) started=parseInstant(run.get("logical_date"));
            if (started==null) throw new IllegalStateException("AIRFLOW_HISTORY_TIMESTAMP_REQUIRED");
            execution.setStartTime(started);
            execution.setCreatedAt(started);
            if (!"running".equals(status)) execution.setEndTime(parseInstant(run.get("end_date")));
            IngestionExecutionLineageSnapshot.apply(execution,runtime);
            if (revision!=null) contracts.bindExactRevision(execution,current,revision.getId(),revision.getEffectiveConfigChecksum());
            if ("failed".equals(status)) {
                execution.setErrorMessage("外部调度报告本次运行失败，请查看本次运行日志。");
                execution.setFailureCategory("RUNTIME");
                execution.setFailureAdvice(ExecutionFailureClassifier.advice("RUNTIME"));
            }
            executions.save(execution);
            existingRuns.add(runId);
        }
        if (requiresRuntimeBinding) {
            history.recordUnavailable(taskId,sourceKey,dagId,"RUNTIME_BINDING_REQUIRED",Instant.now());
            return;
        }
        int next=Math.addExact(offset,page.runs().size());
        boolean more=next<page.totalEntries();
        if (more && page.runs().isEmpty()) throw new IllegalStateException("AIRFLOW_HISTORY_PAGE_DID_NOT_ADVANCE");
        history.recordPage(taskId,sourceKey,dagId,more ? "SCANNING" : "CHECKED",Instant.now(),more ? next : 0,more ? through : null);
    }

    private static Instant parseInstant(Object value) {
        return value==null || value.toString().isBlank() ? null : Instant.parse(value.toString());
    }

    private void recordUnavailable(Long taskId, String sourceKey, String dagId, String status) {
        transactions.executeWithoutResult(tx -> {
            if (tasks.findByIdForUpdate(taskId).isPresent())
                history.recordUnavailable(taskId,sourceKey,dagId,status,Instant.now());
        });
    }

    @Transactional(readOnly = true)
    public Optional<IngestionHistorySyncDTO> getStatus(Long taskId) {
        if (!tasks.existsById(taskId)) return Optional.empty();
        var summary=history.summarize(taskId);
        String status;
        String message;
        if (!enabled) {
            status="DISABLED"; message="历史自动补齐已暂停，当前显示已保存的运行记录。";
        } else if (summary.getSources()==0) {
            status="PENDING"; message="当前尚无历史补齐结果，显示平台已有的运行记录。";
        } else if (summary.getFailed()>0) {
            status="FAILED"; message="历史补齐暂不可用，当前显示已保存的运行记录，请查看接入运行日志。";
        } else if (summary.getUnbound()>0) {
            status="RUNTIME_BINDING_REQUIRED"; message="部分旧运行缺少原执行关联，提交结果仍待核查，当前显示已保存的运行记录。";
        } else if (summary.getUnconfigured()>0) {
            status="NOT_CONFIGURED"; message="外部调度连接尚未配置，当前显示已保存的运行记录。";
        } else if (summary.getPaused()>0) {
            status="SOURCE_DISABLED"; message="部分历史来源已关闭外部调度，当前显示已保存的运行记录。";
        } else if (summary.getScanning()>0) {
            status="SCANNING"; message="后台正在逐页补齐历史，当前显示已保存的运行记录。";
        } else {
            status="CHECKED"; message="已保存最近一次历史检查结果，当前显示平台已有的运行记录。";
        }
        return Optional.of(new IngestionHistorySyncDTO(status,summary.getCheckedAt(),message));
    }
}
