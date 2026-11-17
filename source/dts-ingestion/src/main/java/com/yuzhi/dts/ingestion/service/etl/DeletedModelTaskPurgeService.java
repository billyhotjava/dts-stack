package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Called only after the platform confirms the model head is absent. All task metadata belongs to ingestion. */
@Service
public class DeletedModelTaskPurgeService {
    private final JdbcTemplate jdbc;
    private final AirflowClient airflow;
    private final IngestionRuntimeControl controls;
    private final ObjectMapper mapper;
    public DeletedModelTaskPurgeService(JdbcTemplate jdbc,AirflowClient airflow,IngestionRuntimeControl controls,ObjectMapper mapper) {
        this.jdbc=jdbc;
        this.airflow=airflow;
        this.controls=controls;
        this.mapper=mapper;
    }
    @Transactional
    public boolean deleteWhenIdle(UUID model) throws JsonProcessingException {
        String ref=model.toString();
        var tasks=jdbc.query("select id from ingestion_task where lower(destination_config#>>'{modelTarget,modelSpecId}')=? order by id for update",
            (row,n)->row.getLong(1),ref);
        if (tasks.isEmpty()) return true;
        var dags=jdbc.query("select distinct unnest(dag_ids) from ingestion_model_task_cleanup_scope where model_ref=?",(row,n)->row.getString(1),ref);
        boolean idle=true;
        for (String dag : dags) {
            if (airflow.pauseForModelDeletion(dag) && !airflow.isQuiescentForOdsMaintenance(dag)) idle=false;
        }
        // Pausing future schedules does not terminate a running writer. Its callbacks remain intact while we wait.
        jdbc.update("update ingestion_task set status=case when lower(status)='deleted' then status else 'paused' end,airflow_enabled=false where lower(destination_config#>>'{modelTarget,modelSpecId}')=?",ref);
        Boolean active=jdbc.queryForObject("""
            select exists(select 1 from ingestion_execution e join ingestion_task t on t.id=e.task_id
             where lower(t.destination_config#>>'{modelTarget,modelSpecId}')=?
              and coalesce(lower(e.status),'') not in ('success','failed','cancelled','canceled','skipped'))
             or exists(select 1 from ingestion_rollback_operation o join ingestion_task t on t.id=o.task_id
              where lower(t.destination_config#>>'{modelTarget,modelSpecId}')=? and o.status not in ('COMPLETED','ABORTED','RESTORED'))
            """,Boolean.class,ref,ref);
        if (!idle || Boolean.TRUE.equals(active)) return false;
        var snapshots=jdbc.query("select runtime_controls::text from ingestion_model_task_cleanup_scope where model_ref=?",(row,n)->row.getString(1),ref);
        for (String snapshot : snapshots) for (var control : mapper.readTree(snapshot)) {
            if (!controls.attemptsStopped(control)) return false;
        }
        String result=jdbc.queryForObject("select ingestion_delete_model_tasks(array[?]::text[],false)::text",String.class,ref);
        return !mapper.readTree(result).required("waiting").booleanValue();
    }
}
