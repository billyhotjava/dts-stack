package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtDagService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable cleanup also covers DAGs belonging to models removed by the upgrade migration. */
@Service
public class ModelDeletedDagCleanupService {
    private static final Logger LOG=LoggerFactory.getLogger(ModelDeletedDagCleanupService.class);
    private final JdbcTemplate jdbc;
    private final AirflowClient airflow;
    private final DbtDagService dags;

    public ModelDeletedDagCleanupService(JdbcTemplate jdbc, AirflowClient airflow, DbtDagService dags) {
        this.jdbc=jdbc;
        this.airflow=airflow;
        this.dags=dags;
    }

    // Platform connections run with auto-commit off; without a transaction the ledger delete/retry update is discarded.
    @Scheduled(fixedDelayString="${dts.modeling.deleted-dag-cleanup-delay-ms:10000}")
    @Transactional
    public void cleanup() {
        var pending=jdbc.query("""
            select dag_id from modeling_deleted_plan_dag where attempts<10 and next_attempt_at<=current_timestamp
            order by created_at,dag_id limit 10
            """,(row,n) -> row.getString(1));
        for (String id : pending) {
            try {
                airflow.pauseDagForDeletion(id);
                dags.deletePlanDag(id);
                airflow.deleteDagMetadata(id);
            } catch (RuntimeException failure) {
                // Retry confirmed HTTP/network outages; retain permanent file/configuration failures for repair.
                boolean retry=failure instanceof org.springframework.web.client.ResourceAccessException || failure instanceof org.springframework.web.client.HttpServerErrorException;
                String error=failure.getMessage()==null ? failure.getClass().getSimpleName() : failure.getMessage();
                jdbc.update("""
                    update modeling_deleted_plan_dag set attempts=case when ? then attempts+1 else 10 end,last_error=?,
                        next_attempt_at=current_timestamp+interval '30 seconds' where dag_id=?
                    """,retry,error.substring(0,Math.min(error.length(),2000)),id);
                LOG.error("Model task DAG cleanup failed; retained for retry: dagId={}",id,failure);
                continue;
            }
            jdbc.update("delete from modeling_deleted_plan_dag where dag_id=?",id);
        }
    }
}
