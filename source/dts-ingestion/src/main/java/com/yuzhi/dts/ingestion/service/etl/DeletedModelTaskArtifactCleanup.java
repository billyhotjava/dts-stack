package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

/** Task-owned committed cleanup snapshots. No warehouse SQL or platform database table is read. */
@Component
public class DeletedModelTaskArtifactCleanup {
    private static final Logger LOG=LoggerFactory.getLogger(DeletedModelTaskArtifactCleanup.class);
    private final JdbcTemplate jdbc;
    private final AirflowClient airflow;
    private final AirflowDagService dags;
    private final AddaxJobService jobs;
    private final IngestionRuntimeArtifactService artifacts;
    private final IngestionRuntimeControl controls;
    private final PlatformInfraClient platform;
    private final ObjectMapper mapper;
    record Work(long taskId,List<String> dagIds,List<String> jobPaths,String manifests,String controls) {}
    public DeletedModelTaskArtifactCleanup(JdbcTemplate jdbc,AirflowClient airflow,AirflowDagService dags,
        AddaxJobService jobs,IngestionRuntimeArtifactService artifacts,IngestionRuntimeControl controls,PlatformInfraClient platform,ObjectMapper mapper) {
        this.jdbc=jdbc;this.airflow=airflow;this.dags=dags;this.jobs=jobs;
        this.artifacts=artifacts;this.controls=controls;this.platform=platform;this.mapper=mapper;
    }
    @Scheduled(fixedDelayString="${dts.ingestion.model-delete-cleanup-delay-ms:10000}")
    public void cleanup() {
        var pending=jdbc.query("""
            select task_id,dag_ids,job_paths,runtime_manifests::text,runtime_controls::text from ingestion_deleted_task_artifact
             where attempts<10 and next_attempt_at<=current_timestamp order by created_at,task_id limit 10
            """,(row,n)->new Work(row.getLong(1),List.of((String[])row.getArray(2).getArray()),
                List.of((String[])row.getArray(3).getArray()),row.getString(4),row.getString(5)));
        for (Work work : pending) {
            try {
                boolean idle=true;
                for (String dag : work.dagIds()) if (airflow.pauseForModelDeletion(dag) && !airflow.isQuiescentForOdsMaintenance(dag)) idle=false;
                for (var control : mapper.readTree(work.controls())) if (!controls.attemptsStopped(control)) idle=false;
                if (!idle) {
                    jdbc.update("update ingestion_deleted_task_artifact set last_error='WAITING_FOR_RUNNING_TASK',next_attempt_at=current_timestamp+interval '30 seconds' where task_id=?",work.taskId());
                    continue;
                }
                for (var manifest : mapper.readTree(work.manifests())) artifacts.cleanupDeletedModelFiles(manifest);
                for (String dag : work.dagIds()) {
                    dags.deleteModelDagFile(dag);
                    airflow.deleteDagStrict(dag);
                }
                for (String job : work.jobPaths()) jobs.deleteJobIfExists(job);
                platform.removeDeletedTaskLineageReceipt(work.taskId());
            } catch (RuntimeException | IOException failure) {
                String error=failure.getMessage()==null ? failure.getClass().getSimpleName() : failure.getMessage();
                jdbc.update("update ingestion_deleted_task_artifact set attempts=case when ? then attempts+1 else 10 end,last_error=?,next_attempt_at=current_timestamp+interval '30 seconds' where task_id=?",
                    transientFailure(failure),error.substring(0,Math.min(error.length(),2000)),work.taskId());
                LOG.error("Deleted model task artifact cleanup retained: taskId={}",work.taskId(),failure);
                continue;
            }
            jdbc.update("delete from ingestion_deleted_task_artifact where task_id=?",work.taskId());
        }
    }
    static boolean transientFailure(Throwable failure) {
        for (Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if (cause instanceof ResourceAccessException || cause instanceof HttpServerErrorException) return true;
            // During ingestion-first upgrade the old platform rejects the not-yet-deployed callback/existence route (401/404).
            if (cause instanceof HttpClientErrorException http) {
                int status=http.getStatusCode().value();
                if (status==401 || status==404 || status==429) return true;
            }
        }
        return false;
    }
}
