package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Durable notifications plus a bounded owner-side scan; a failed existence check never means that models are absent. */
@Component
public class DeletedModelTaskCleanupWorker {
    private static final Logger LOG=LoggerFactory.getLogger(DeletedModelTaskCleanupWorker.class);
    private final JdbcTemplate jdbc;
    private final PlatformInfraClient platform;
    private final DeletedModelTaskPurgeService purge;
    private String lastModel="";
    public DeletedModelTaskCleanupWorker(JdbcTemplate jdbc,PlatformInfraClient platform,DeletedModelTaskPurgeService purge) {
        this.jdbc=jdbc;
        this.platform=platform;
        this.purge=purge;
    }
    public void modelDeleted(UUID model) {
        jdbc.update("insert into ingestion_model_deletion(model_spec_id) values (?) on conflict(model_spec_id) do nothing",model);
    }
    @Scheduled(fixedDelayString="${dts.ingestion.deleted-model-reconcile-delay-ms:30000}")
    public void reconcileBindings() {
        var refs=jdbc.query("""
            select distinct lower(destination_config#>>'{modelTarget,modelSpecId}') as model_id from ingestion_task
             where lower(destination_config#>>'{modelTarget,modelSpecId}')>?
              and lower(destination_config#>>'{modelTarget,modelSpecId}') ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
             order by model_id limit 200
            """,(row,n)->UUID.fromString(row.getString(1)),lastModel);
        if (refs.isEmpty()) {lastModel="";return;}
        var present=platform.existingModelIds(refs);
        for (UUID ref : refs) if (!present.contains(ref)) modelDeleted(ref);
        lastModel=refs.getLast().toString();
    }
    @Scheduled(fixedDelayString="${dts.ingestion.deleted-model-cleanup-delay-ms:10000}")
    public void cleanupModels() {
        var models=jdbc.query("select model_spec_id from ingestion_model_deletion where attempts<10 and next_attempt_at<=current_timestamp order by created_at,model_spec_id limit 10",
            (row,n)->row.getObject(1,UUID.class));
        for (UUID model : models) {
            try {
                boolean bound=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from ingestion_task where lower(destination_config#>>'{modelTarget,modelSpecId}')=?)",Boolean.class,model.toString()));
                if (bound) {
                    if (platform.existingModelIds(List.of(model)).contains(model)) {
                        waitFor(model,"MODEL_STILL_EXISTS");
                        continue;
                    }
                    if (!purge.deleteWhenIdle(model)) {
                        waitFor(model,"WAITING_FOR_RUNNING_TASK");
                        continue;
                    }
                }
            } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException failure) {
                boolean retry=DeletedModelTaskArtifactCleanup.transientFailure(failure);
                String error=failure.getMessage()==null ? failure.getClass().getSimpleName() : failure.getMessage();
                jdbc.update("update ingestion_model_deletion set attempts=case when ? then attempts+1 else 10 end,last_error=?,next_attempt_at=current_timestamp+interval '30 seconds' where model_spec_id=?",
                    retry,error.substring(0,Math.min(error.length(),2000)),model);
                LOG.error("Ingestion model deletion retained: modelSpecId={}",model,failure);
                continue;
            }
            jdbc.update("delete from ingestion_model_deletion where model_spec_id=?",model);
            LOG.info("Ingestion tasks for deleted model cleaned: modelSpecId={}",model);
        }
    }
    private void waitFor(UUID model,String reason) {
        jdbc.update("update ingestion_model_deletion set last_error=?,next_attempt_at=current_timestamp+interval '30 seconds' where model_spec_id=?",reason,model);
    }
}
